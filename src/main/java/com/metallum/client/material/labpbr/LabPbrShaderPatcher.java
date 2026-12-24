package com.metallum.client.material.labpbr;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import com.metallum.Metallum;
import com.metallum.client.hdr.MetallumMaterialShaderPatcher;
import com.metallum.client.lighting.shader.EnvironmentShadowBindingAbi;

/**
 * Adds the inexpensive, texture-authored LabPBR 1.3 terrain channels to the Sodium material
 * shader. The packed block material remains the fallback whenever the sidecar atlas marks a
 * texel as absent.
 *
 * <p>This adapter intentionally runs after the Metallum material and advanced-lighting
 * adapters. That gives LabPBR the existing material, clustered-light, and reflection paths
 * without changing their ABI.</p>
 */
public final class LabPbrShaderPatcher {
    public static final String NORMAL_SAMPLER = LabPbrBindingAbi.NORMAL_SAMPLER;
    public static final String SPECULAR_SAMPLER = LabPbrBindingAbi.SPECULAR_SAMPLER;
    public static final int NORMAL_TEXTURE_SLOT = LabPbrBindingAbi.NORMAL_SLOT;
    public static final int SPECULAR_TEXTURE_SLOT = LabPbrBindingAbi.SPECULAR_SLOT;
    public static final String MARKER = "METALLUM_LABPBR_TERRAIN_V1";
    public record Result(String source, boolean success, String failureReason) {
        private static Result success(String source) { return new Result(source, true, ""); }
        private static Result failure(String source, String reason) { return new Result(source, false, reason); }
    }

    private static final String ANCHOR = "    vec3 metallumDirectNormal = metallumSafeNormalV1(\n"
            + "            metallumDerivativeNormal);\n";

    private LabPbrShaderPatcher() {}

    /** General entry point for the generation pipeline; non-terrain shaders pass through unchanged. */
    public static Result patch(String source) {
        Objects.requireNonNull(source, "source");
        if (!source.contains("metallumRainCandidate")) {
            return Result.success(source);
        }
        return patchTerrainFragment(source);
    }

    /** Path-aware entry point used by the renderer's per-shader generation pipeline. */
    public static Result patch(String namespace, String path,
            MetallumMaterialShaderPatcher.Stage stage, String source) {
        return patch(namespace, path, stage, source, true);
    }

    /** Variant-aware entry point: ambient-only terrain helpers do not evaluate celestial diffuse. */
    public static Result patch(String namespace, String path,
            MetallumMaterialShaderPatcher.Stage stage, String source,
            boolean allowThinSssForVariant) {
        return patch(namespace, path, stage, source, allowThinSssForVariant, true);
    }

    /** Fallback-only variants retain thin SSS without authored normal or material channels. */
    public static Result patch(String namespace, String path,
            MetallumMaterialShaderPatcher.Stage stage, String source,
            boolean allowThinSssForVariant, boolean authoredMaps) {
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(stage, "stage");
        Objects.requireNonNull(source, "source");
        if (!namespace.equals("sodium")
                || !path.equals("blocks/block_layer_opaque")
                || stage != MetallumMaterialShaderPatcher.Stage.FRAGMENT) {
            return Result.success(source);
        }
        return patchTerrainFragment(source,
                allowThinSssForVariant ? ThinSssConfig.activeMode() : ThinSssMode.OFF, authoredMaps);
    }

    /** Patches only the already-adapted Sodium terrain fragment shader; unsupported sources fail closed. */
    public static Result patchTerrainFragment(String source) {
        return patchTerrainFragment(source, ThinSssConfig.activeMode(), true);
    }

    private static Result patchTerrainFragment(String source, ThinSssMode mode, boolean authoredMaps) {
        Objects.requireNonNull(source, "source");
        boolean thinSssEnabled = thinSssShaderEnabled(source, mode != ThinSssMode.OFF);
        // The three-argument clustered overload passes zero transmission and keeps direct lighting.
        boolean localSss = thinSssEnabled && mode == ThinSssMode.ALL;
        if (!authoredMaps) return thinSssEnabled ? patchFallbackThinSss(source, localSss) : Result.success(source);
        if (source.contains(MARKER)) {
            return source.contains(NORMAL_SAMPLER) && source.contains(SPECULAR_SAMPLER)
                    ? Result.success(source)
                    : Result.failure(source, "LabPBR marker is present without its sampler ABI");
        }
        if (!source.contains("METALLUM_ADVANCED_DIRECT_LIGHTING_V1")
                || !source.contains("metallumResolveSurfaceMaterialV1(")
                || !source.contains("in vec2 v_TexCoord;")
                || !source.contains(ANCHOR)) {
            return Result.failure(source, "source is not a supported adapted Sodium terrain fragment");
        }
        if (source.contains(NORMAL_SAMPLER) || source.contains(SPECULAR_SAMPLER)) {
            return Result.failure(source, "LabPBR sampler name collision");
        }

        String patched = insertAfterVersion(source, samplerDeclarations(thinSssEnabled));
        if (patched == null) return Result.failure(source, "missing shader version directive");
        String structAnchor = "};\n\nMetallumSurfaceMaterialV1 metallumResolveSurfaceMaterialV1(";
        if (!patched.contains(structAnchor)) {
            return Result.failure(source, "surface material ABI anchor changed");
        }
        patched = patched.replace(structAnchor,
                "            };\n\n" + shaderHelpers()
                        + "\n            MetallumSurfaceMaterialV1 metallumResolveSurfaceMaterialV1(");
        String structFields = "    float opticalDepth;\n    uint kind;";
        if (!patched.contains(structFields)) {
            return Result.failure(source, "surface material fields anchor changed");
        }
        patched = patched.replace(structFields,
                "    float opticalDepth;\n    vec3 labPbrMetalF0;\n    uint kind;");
        patched = patchF0AndDefaults(patched);
        if (patched == null) {
            return Result.failure(source, "LabPBR F0 material helper anchors changed");
        }

        // Presence lives in the normal sidecar's alpha byte: 85 normal, 170 specular, 255 both.
        // An absent texel leaves every legacy block heuristic exactly authoritative.
        String normalHook = ANCHOR
                + "    vec2 metallumLabPbrDuvDxV1 = dFdx(v_TexCoord);\n"
                + "    vec2 metallumLabPbrDuvDyV1 = dFdy(v_TexCoord);\n"
                + "    vec4 metallumLabPbrNormalSample = metallumLabPbrSampleV1("
                + NORMAL_SAMPLER + ", v_TexCoord, metallumLabPbrDuvDxV1, metallumLabPbrDuvDyV1);\n"
                + "    vec4 metallumLabPbrSpecularSample = metallumLabPbrSampleV1("
                + SPECULAR_SAMPLER + ", v_TexCoord, metallumLabPbrDuvDxV1, metallumLabPbrDuvDyV1);\n"
                + "    int metallumLabPbrPresence = int(round(clamp("
                + "metallumLabPbrNormalSample.a, 0.0, 1.0) * 255.0));\n"
                + "    metallumLabPbrGeometricNormalV1 = metallumDirectNormal;\n"
                + "    bool metallumLabPbrHasNormal = metallumLabPbrPresence == 85"
                + " || metallumLabPbrPresence == 255;\n"
                + "    bool metallumLabPbrHasSpecular = metallumLabPbrPresence == 170"
                + " || metallumLabPbrPresence == 255;\n"
                + sssDecodeHook(thinSssEnabled, LabPbrFormat.SSS_MAX_WEIGHT, styleStrengthExpression(true),
                        LabPbrFormat.SSS_MAX_EFFECTIVE_WEIGHT, userSssStrengthExpression())
                + "    metallumLabPbrHasNormalV1 = metallumLabPbrHasNormal;\n"
                + "    metallumLabPbrAmbientOcclusionV1 = metallumLabPbrHasNormal"
                + " ? clamp(metallumLabPbrNormalSample.b, 0.0, 1.0) : 1.0;\n"
                + "    vec3 metallumLabPbrShadedNormal = metallumDirectNormal;\n"
                + "    vec3 metallumLabPbrMappedNormal = metallumLabPbrTangentNormalV1("
                + "metallumDirectNormal, metallumLabPbrNormalSample.rg, "
                + "metallumLightingPosition, metallumLabPbrDuvDxV1, metallumLabPbrDuvDyV1);\n"
                + "    metallumLabPbrShadedNormal = metallumLabPbrHasNormal"
                + " ? metallumLabPbrMappedNormal : metallumDirectNormal;\n";
        patched = patched.replace(ANCHOR, normalHook);
        patched = patched.replace(
                "    if (metallumTaggedL8Surface || metallumRainyL8Surface) {",
                "    if (metallumTaggedL8Surface || metallumRainyL8Surface || metallumLabPbrHasSpecular) {");
        String rainCandidateAnchor = "            && metallumSkyVisibility > 0.0\n"
                + "            && ((metallumMaterial >> 7u) & 1u) != 0u;";
        if (!patched.contains(rainCandidateAnchor)) {
            return Result.failure(source, "LabPBR rain eligibility anchor changed");
        }
        patched = patched.replace(rainCandidateAnchor,
                "            && metallumSkyVisibility > 0.0\n"
                        + "            && (((metallumMaterial >> 7u) & 1u) != 0u\n"
                        + "            || metallumLabPbrHasSpecular);");
        String materialDeclaration = "MetallumSurfaceMaterialV1 metallumSurfaceMaterial =";
        int materialStart = patched.indexOf(materialDeclaration);
        int resolverStart = materialStart < 0 ? -1
                : patched.indexOf("metallumResolveSurfaceMaterialV1(", materialStart);
        int resolverEnd = resolverStart < 0 ? -1 : patched.indexOf(");", resolverStart);
        if (resolverEnd < 0) return Result.failure(source, "LabPBR resolver insertion anchor changed");
        resolverEnd += 2;
        String materialOverrides = "\n        if (metallumLabPbrHasSpecular) {\n"
                + "            metallumApplyLabPbrSpecularV1(metallumSurfaceMaterial, "
                + "metallumLabPbrSpecularSample, metallumPreparedAlbedo);\n"
                + (patched.contains("METALLUM_GEOMETRY_REFLECTION_V1") ? ""
                        : "            color.rgb *= 1.0 - metallumSurfaceMaterial.metalness;\n")
                + "        }";
        patched = patched.substring(0, resolverEnd) + materialOverrides + patched.substring(resolverEnd);
        patched = patched.replace(
                "                || metallumSurfaceMaterial.wetness\n                > 0.0;",
                "                || metallumSurfaceMaterial.wetness\n                > 0.0\n"
                        + "                || metallumLabPbrHasSpecular;");
        patched = patched.replace(
                "                    ? 1.0 : metallumSurfaceMaterial.wetness;",
                "                    || metallumLabPbrHasSpecular ? 1.0 : metallumSurfaceMaterial.wetness;");
        if (!patched.contains("METALLUM_GEOMETRY_REFLECTION_V1")) {
            String diffuseGate = "            float metallumDiffuseWeight =\n"
                    + "                    (1.0 - metallumSurfaceMaterial.metalness * 0.52)\n"
                    + "                    * (1.0 - metallumSurfaceMaterial.transmission);\n";
            if (!patched.contains(diffuseGate)) {
                return Result.failure(source, "LabPBR conductor diffuse anchor changed");
            }
            patched = patched.replace(diffuseGate, diffuseGate
                    + "            if (metallumLabPbrHasSpecular) {\n"
                    + "                metallumDiffuseWeight = (1.0 - metallumSurfaceMaterial.metalness)\n"
                    + "                        * (1.0 - metallumSurfaceMaterial.transmission);\n"
                    + "            }\n");
        }

        // Keep the geometric normal for rain exposure. Use the mapped normal in all later
        // material/direct-light evaluation so normal-only LabPBR packs still affect diffuse light.
        materialStart = patched.indexOf(materialDeclaration);
        int directEnd = patched.indexOf("    color.rgb += metallumEvaluateClusteredDirectV1(", materialStart);
        if (materialStart < 0 || directEnd < 0) {
            return Result.failure(source, "LabPBR direct-light region anchors changed");
        }
        String materialRegion = patched.substring(materialStart, directEnd)
                .replace("metallumDirectNormal", "metallumLabPbrShadedNormal")
                .replace("            metallumLabPbrShadedNormal = metallumWaterWaveNormal;\n",
                        "            if (metallumWaterSurface) metallumLabPbrShadedNormal = metallumWaterWaveNormal;\n");
        patched = patched.substring(0, materialStart) + materialRegion + patched.substring(directEnd);
        int directNormalStart = patched.indexOf("    color.rgb += metallumEvaluateClusteredDirectV1(", materialStart);
        int fogStart = patched.indexOf("    fragColor = _linearFog(color,", directNormalStart);
        if (directNormalStart >= 0 && fogStart > directNormalStart) {
            String directTail = patched.substring(directNormalStart, fogStart)
                    .replace("metallumDirectNormal", "metallumLabPbrShadedNormal");
            patched = patched.substring(0, directNormalStart) + directTail + patched.substring(fogStart);
        }
        String diffuseEnvironmentCall = "metallumEvaluateEnvironmentV1(\n"
                + "            metallumLightingPosition, metallumDirectNormal,\n"
                + "            metallumPlantCarrier == 7u ? normalize(metallumEnvironment.worldUpAndMedium.xyz) : metallumDirectNormal,\n"
                + "            metallumPreparedAlbedo, metallumSkyVisibility,\n"
                + "            metallumMaterial, metallumTintColor.a);";
        String mappedDiffuseEnvironmentCall = diffuseEnvironmentCall.replace("metallumDirectNormal", "metallumLabPbrShadedNormal");
        if (!patched.contains(diffuseEnvironmentCall) && !patched.contains(mappedDiffuseEnvironmentCall)) {
            return Result.failure(source, "LabPBR diffuse environment normal anchor changed");
        }
        patched = patched.replace(diffuseEnvironmentCall, mappedDiffuseEnvironmentCall);

        // AO belongs to indirect environment lighting. Keep the direct-light term untouched.
        patched = patchIndirectAo(patched);
        if (patched == null) {
            return Result.failure(source, "LabPBR indirect ambient/GI anchors changed");
        }
        patched = patchShadowReceiverNormals(patched);
        if (patched == null) {
            return Result.failure(source, "LabPBR geometric shadow normal anchors changed");
        }
        if (thinSssEnabled) {
            patched = patchThinSssDirectionalSplit(patched, LabPbrFormat.SSS_MAX_EFFECTIVE_WEIGHT);
            if (patched == null) {
                return Result.failure(source, "LabPBR celestial diffuse anchor changed for thin SSS");
            }
        }
        // LabPBR's fully-emissive alpha sentinel is independent from the packed block emission.
        // max() preserves an already-authored block emission without adding it a second time.
        String beforeFog = "    color.rgb += metallumEvaluateClusteredDirectV1(\n"
                + "            metallumLightingPosition, metallumLabPbrShadedNormal,\n"
                + "            metallumPreparedAlbedo);\n";
        String localDirectCall = localSss
                ? beforeFog.replace("metallumPreparedAlbedo);",
                        "metallumPreparedAlbedo, metallumLabPbrSssWeightV1);")
                : beforeFog;
        if (patched.contains(beforeFog)) {
            patched = patched.replace(beforeFog, localDirectCall
                    + "    int metallumLabPbrEmissionCode = int(round("
                    + "metallumLabPbrSpecularSample.a * 255.0));\n"
                    + "    if (metallumLabPbrHasSpecular && metallumLabPbrEmissionCode < 255) {\n"
                    + "        float metallumLabPbrEmissiveScale = (metallumEnvironment.materialContract.x == "
                    + EnvironmentShadowBindingAbi.MATERIAL_CONTRACT_VERSION + "u ? clamp("
                    + "metallumEnvironment.styleSurfaceAndWave.y, 0.0, 4.0) : 1.0);\n"
                    + "        float metallumLabPbrEmissionStrength = "
                    + "4.0 * float(metallumLabPbrEmissionCode) / 254.0 * metallumLabPbrEmissiveScale;\n"
                    + "        color.rgb = max(color.rgb, metallumUnlitBase "
                    + "* metallumLabPbrEmissionStrength);\n"
                    + "    }\n");
            if (localSss && !patched.contains(
                    "metallumPreparedAlbedo, metallumLabPbrSssWeightV1);")) {
                return Result.failure(source, "LabPBR local SSS call anchor changed");
            }
        } else {
            return Result.failure(source, "LabPBR emission insertion anchor changed");
        }
        if (!patched.contains("metallumLabPbrHasSpecular) {")) {
            return Result.failure(source, "LabPBR terrain insertion anchors changed");
        }
        Result geometry = LabPbrGeometryShaderPatcher.patch(patched);
        if (!geometry.success()) {
            return Result.failure(source, "LabPBR geometry source patch failed: " + geometry.failureReason());
        }
        return Result.success(geometry.source());
    }

    private static final String FALLBACK_SSS_MARKER = "METALLUM_LABPBR_FALLBACK_SSS_V1";

    private static Result patchFallbackThinSss(String source, boolean localSss) {
        if (source.contains(FALLBACK_SSS_MARKER)) return Result.success(source);
        if (!source.contains("METALLUM_ADVANCED_DIRECT_LIGHTING_V1")
                || !source.contains("in vec2 v_TexCoord;") || !source.contains(ANCHOR)
                || source.contains(NORMAL_SAMPLER) || source.contains(SPECULAR_SAMPLER)) {
            return Result.failure(source, "source is not a supported fallback thin SSS terrain fragment");
        }
        String declarations = "\n// " + FALLBACK_SSS_MARKER + "\n"
                + "layout(binding = " + SPECULAR_TEXTURE_SLOT + ") uniform sampler2D " + SPECULAR_SAMPLER + ";\n"
                + "float metallumLabPbrSssWeightV1 = 0.0;\n";
        String patched = insertAfterVersion(source, declarations);
        if (patched == null) return Result.failure(source, "missing shader version directive");
        String hook = ANCHOR
                + "    vec2 metallumLabPbrDuvDxV1 = dFdx(v_TexCoord);\n"
                + "    vec2 metallumLabPbrDuvDyV1 = dFdy(v_TexCoord);\n"
                + sssDecodeHook(true, LabPbrFormat.SSS_MAX_WEIGHT, styleStrengthExpression(true),
                        LabPbrFormat.SSS_MAX_EFFECTIVE_WEIGHT, userSssStrengthExpression());
        patched = patched.replace(ANCHOR, hook);
        patched = patchThinSssDirectionalSplit(patched, LabPbrFormat.SSS_MAX_EFFECTIVE_WEIGHT);
        if (patched == null) return Result.failure(source, "fallback thin SSS celestial anchor changed");
        String direct = "    color.rgb += metallumEvaluateClusteredDirectV1(\n"
                + "            metallumLightingPosition, metallumDirectNormal,\n"
                + "            metallumPreparedAlbedo);\n";
        if (!patched.contains(direct)) return Result.failure(source, "fallback thin SSS direct-light anchor changed");
        if (localSss) {
            patched = patched.replace(direct, direct.replace("metallumPreparedAlbedo);",
                    "metallumPreparedAlbedo, metallumLabPbrSssWeightV1);"));
        }
        return Result.success(patched);
    }

    private static String insertAfterVersion(String source, String insertion) {
        int versionEnd = source.indexOf('\n', source.indexOf("#version"));
        if (versionEnd < 0) return null;
        return source.substring(0, versionEnd + 1) + insertion + source.substring(versionEnd + 1);
    }

    static String samplerDeclarations(boolean thinSssEnabled) {
        return "\n// " + MARKER + "\n"
                + "layout(binding = " + NORMAL_TEXTURE_SLOT + ") uniform sampler2D " + NORMAL_SAMPLER + ";\n"
                + "layout(binding = " + SPECULAR_TEXTURE_SLOT + ") uniform sampler2D " + SPECULAR_SAMPLER + ";\n"
                + (thinSssEnabled ? "float metallumLabPbrSssWeightV1 = 0.0;\n" : "")
                + "float metallumLabPbrAmbientOcclusionV1 = 1.0;\n"
                + "bool metallumLabPbrHasNormalV1 = false;\n"
                + "vec3 metallumLabPbrGeometricNormalV1 = vec3(0.0, 0.0, 1.0);\n"
                + "vec4 metallumLabPbrSampleV1(sampler2D dataMap, vec2 uv, vec2 du, vec2 dv) {\n"
                + "    vec2 mapSize = vec2(textureSize(dataMap, 0));\n"
                + "    vec2 dx = du * mapSize, dy = dv * mapSize;\n"
                + "    float footprintSquared = max(dot(dx, dx), dot(dy, dy));\n"
                + "    float lod = floor(0.5 + 0.5 * log2(max(footprintSquared, 1.0)));\n"
                + "    lod = clamp(lod, 0.0, float(max(textureQueryLevels(dataMap) - 1, 0)));\n"
                + "    return textureLod(dataMap, uv, lod);\n"
                + "}\n";
    }

    static String sssDecodeHook(boolean enabled) {
        return sssDecodeHook(enabled, LabPbrFormat.SSS_MAX_WEIGHT);
    }

    static String sssDecodeHook(boolean enabled, float maxWeight) {
        return sssDecodeHook(enabled, maxWeight, "1.0", maxWeight);
    }

    static String sssDecodeHook(
            boolean enabled, float maxWeight, String styleStrengthExpression, float maximumStyledWeight
    ) {
        return sssDecodeHook(enabled, maxWeight, styleStrengthExpression, maximumStyledWeight, "1.0");
    }

    static String sssDecodeHook(
            boolean enabled,
            float maxWeight,
            String styleStrengthExpression,
            float maximumStyledWeight,
            String userStrengthExpression
    ) {
        if (!enabled) return "";
        float safeMaxWeight = Float.isFinite(maxWeight)
                ? Math.clamp(maxWeight, 0.0f, LabPbrFormat.SSS_MAX_WEIGHT * LabPbrFormat.SSS_MAX_STRENGTH)
                : LabPbrFormat.SSS_MAX_WEIGHT;
        float safeMaximumStyledWeight = Float.isFinite(maximumStyledWeight)
                ? Math.clamp(maximumStyledWeight, 0.0f, LabPbrFormat.SSS_MAX_EFFECTIVE_WEIGHT)
                : LabPbrFormat.SSS_MAX_WEIGHT;
        boolean hasDynamicUserStrength = userStrengthExpression != null && !"1.0".equals(userStrengthExpression);
        String userStrengthDecl = hasDynamicUserStrength
                ? "    float metallumLabPbrUserSssStrengthV1 = clamp(" + userStrengthExpression
                + ", 0.0, " + Float.toString(LabPbrFormat.SSS_MAX_STRENGTH) + ");\n"
                : "";
        String userMultiplier = hasDynamicUserStrength ? " * metallumLabPbrUserSssStrengthV1" : "";
        return "    bool metallumLabPbrSssUvValidV1 = !any(isnan(v_TexCoord))"
                + " && !any(isinf(v_TexCoord))"
                + " && all(greaterThanEqual(v_TexCoord, vec2(0.0)))"
                + " && all(lessThanEqual(v_TexCoord, vec2(1.0)));\n"
                + "    float metallumLabPbrSssBlueV1 = 0.0;\n"
                + "    if (metallumLabPbrSssUvValidV1) {\n"
                + "        vec2 metallumLabPbrSssMapSizeV1 = vec2(textureSize(" + SPECULAR_SAMPLER + ", 0));\n"
                + "        vec2 metallumLabPbrSssDxV1 = metallumLabPbrDuvDxV1 * metallumLabPbrSssMapSizeV1;\n"
                + "        vec2 metallumLabPbrSssDyV1 = metallumLabPbrDuvDyV1 * metallumLabPbrSssMapSizeV1;\n"
                + "        float metallumLabPbrSssFootprintSquaredV1 = max(dot(metallumLabPbrSssDxV1, metallumLabPbrSssDxV1), dot(metallumLabPbrSssDyV1, metallumLabPbrSssDyV1));\n"
                + "        int metallumLabPbrSssMaxLodV1 = max(textureQueryLevels(" + SPECULAR_SAMPLER + ") - 1, 0);\n"
                + "        int metallumLabPbrSssLodV1 = int(clamp(floor(0.5 + 0.5 * log2(max(metallumLabPbrSssFootprintSquaredV1, 1.0))), 0.0, float(metallumLabPbrSssMaxLodV1)));\n"
                + "        ivec2 metallumLabPbrSssLevelSizeV1 = textureSize(" + SPECULAR_SAMPLER + ", metallumLabPbrSssLodV1);\n"
                + "        ivec2 metallumLabPbrSssTexelV1 = ivec2(floor(v_TexCoord * vec2(metallumLabPbrSssLevelSizeV1)));\n"
                + "        metallumLabPbrSssTexelV1 = clamp(metallumLabPbrSssTexelV1, ivec2(0), metallumLabPbrSssLevelSizeV1 - ivec2(1));\n"
                + "        metallumLabPbrSssBlueV1 = texelFetch(" + SPECULAR_SAMPLER + ", metallumLabPbrSssTexelV1, metallumLabPbrSssLodV1).b;\n"
                + "    }\n"
                + "    bool metallumLabPbrSssBlueValidV1 = !isnan(metallumLabPbrSssBlueV1)"
                + " && !isinf(metallumLabPbrSssBlueV1)"
                + " && metallumLabPbrSssBlueV1 >= 0.0"
                + " && metallumLabPbrSssBlueV1 <= 1.0;\n"
                + "    int metallumLabPbrSssCodeV1 = metallumLabPbrSssBlueValidV1"
                + " ? int(round(metallumLabPbrSssBlueV1 * 255.0)) : 0;\n"
                + "    float metallumLabPbrSssDecodedV1 = metallumLabPbrSssUvValidV1"
                + " && metallumLabPbrSssBlueValidV1"
                + " && metallumLabPbrSssCodeV1 >= " + LabPbrFormat.SSS_FIRST_CODE
                + " && metallumLabPbrSssCodeV1 <= " + LabPbrFormat.SSS_LAST_CODE
                + " ? clamp(float(metallumLabPbrSssCodeV1 - " + LabPbrFormat.SSS_FIRST_CODE
                + ") / 190.0, 0.0, 1.0) : 0.0;\n"
                + userStrengthDecl
                + "    float metallumLabPbrStyleSssStrengthV1 = clamp(" + styleStrengthExpression
                + ", 0.0, " + Float.toString(LabPbrFormat.SSS_MAX_STYLE_STRENGTH) + ");\n"
                + "    metallumLabPbrSssWeightV1 = min(" + Float.toString(safeMaximumStyledWeight)
                + ", " + Float.toString(safeMaxWeight)
                + " * metallumLabPbrSssDecodedV1" + userMultiplier + " * metallumLabPbrStyleSssStrengthV1);\n";
    }

    static String styleStrengthExpression(final boolean thinSss) {
        String field = thinSss ? "metallumEnvironment.styleLightingAndSss.z"
                : "metallumEnvironment.styleLightingAndSss.x";
        return "(metallumEnvironment.materialContract.x == "
                + EnvironmentShadowBindingAbi.MATERIAL_CONTRACT_VERSION + "u ? "
                + field + " : 1.0)";
    }

    static String userSssStrengthExpression() {
        return "(metallumEnvironment.materialContract.x == "
                + EnvironmentShadowBindingAbi.MATERIAL_CONTRACT_VERSION + "u ? "
                + "metallumEnvironment.styleLightingAndSss.y : 1.0)";
    }

    static boolean thinSssShaderEnabled(String source, boolean requestedForThisRun) {
        // Ambient-only variants deliberately remove celestial lighting; keep them byte-for-byte
        // on that contract even when the full Advanced flavor enables thin SSS.
        return requestedForThisRun && !source.contains("#define METALLUM_REFLECTION_AMBIENT_ONLY");
    }

    static boolean thinSssShaderEnabled(
            String source, boolean requestedForThisRun, boolean allowThinSssForVariant
    ) {
        return allowThinSssForVariant && thinSssShaderEnabled(source, requestedForThisRun);
    }

    /** Splits the bounded celestial diffuse response and flips only the SSS shadow receiver bias normal. */
    static String patchThinSssDirectionalSplit(String source) {
        return patchThinSssDirectionalSplit(source, LabPbrFormat.SSS_MAX_WEIGHT);
    }

    static String patchThinSssDirectionalSplit(String source, float maxWeight) {
        float safeMaxWeight = Float.isFinite(maxWeight)
                ? Math.clamp(maxWeight, 0.0f, LabPbrFormat.SSS_MAX_EFFECTIVE_WEIGHT)
                : LabPbrFormat.SSS_MAX_WEIGHT;
        String signature = "vec3 metallumEvaluateEnvironmentV1(";
        int searchFrom = 0;
        int functionStart;
        while ((functionStart = source.indexOf(signature, searchFrom)) >= 0) {
            int bodyStart = source.indexOf('{', functionStart);
            int prototypeEnd = source.indexOf(';', functionStart);
            if (bodyStart < 0 || (prototypeEnd >= 0 && prototypeEnd < bodyStart)) {
                searchFrom = functionStart + signature.length();
                continue;
            }
            int depth = 1;
            int functionEnd = bodyStart + 1;
            while (functionEnd < source.length() && depth > 0) {
                char c = source.charAt(functionEnd++);
                if (c == '{') depth++;
                else if (c == '}') depth--;
            }
            if (depth != 0) return null;

            String function = source.substring(functionStart, functionEnd);
            String lobeNormal = function.contains("vec3 skyNormal,") ? "skyNormal" : "normal";
            String frontAnchor = "float nDotL = max(dot(" + lobeNormal + ", toLight), 0.0);";
            int frontStart = function.indexOf(frontAnchor);
            if (frontStart < 0) {
                searchFrom = functionEnd;
                continue;
            }
            int frontLineStart = function.lastIndexOf('\n', frontStart) + 1;
            String indentation = function.substring(frontLineStart, frontStart);
            if (!indentation.isBlank() && !indentation.chars().allMatch(c -> c == ' ' || c == '\t')) {
                searchFrom = functionEnd;
                continue;
            }
            String anchor = frontAnchor + "\n" + indentation
                    + "float directionalWeight = skyOcclusion * nDotL;";
            String split = "float metallumFrontCelestial = max(dot(" + lobeNormal + ", toLight), 0.0);\n"
                    + indentation + "float metallumBackCelestial = max(dot(-" + lobeNormal + ", toLight), 0.0);\n"
                    + indentation + "float metallumThinSssWeight = min(0.8, clamp(metallumLabPbrSssWeightV1, 0.0, "
                    + Float.toString(safeMaxWeight) + "));\n"
                    + indentation + "float directionalWeight = skyOcclusion * max(metallumFrontCelestial,"
                    + " metallumThinSssWeight * metallumBackCelestial);";
            if (function.contains("metallumThinSssWeight")) return null;
            if (!function.contains(anchor)) {
                searchFrom = functionEnd;
                continue;
            }
            function = function.replace(anchor, split);
            String mappedShadowCall = "metallumSunVisibilityV1(viewPosition, metallumLabPbrHasNormalV1"
                    + " ? metallumLabPbrGeometricNormalV1 : normal)";
            String orientedMappedShadowCall = "metallumSunVisibilityV1(viewPosition, "
                    + "metallumLabPbrHasNormalV1"
                    + " ? (dot(metallumLabPbrGeometricNormalV1, toLight) < 0.0"
                    + " ? -metallumLabPbrGeometricNormalV1 : metallumLabPbrGeometricNormalV1)"
                    + " : (dot(normal, toLight) < 0.0 ? -normal : normal))";
            if (function.contains(mappedShadowCall)) {
                function = function.replace(mappedShadowCall, orientedMappedShadowCall);
            } else {
                String shadowCall = "metallumSunVisibilityV1(viewPosition, normal)";
                if (function.contains(shadowCall)) {
                    function = function.replace(shadowCall,
                            "metallumSunVisibilityV1(viewPosition, "
                                    + "(dot(normal, toLight) < 0.0 ? -normal : normal))");
                }
            }
            if (!function.contains("dot(normal, toLight) < 0.0 ? -normal : normal")
                    && !function.contains("dot(metallumLabPbrGeometricNormalV1, toLight) < 0.0")) {
                return null;
            }
            return source.substring(0, functionStart) + function + source.substring(functionEnd);
        }
        return null;
    }

    private static String shaderHelpers() {
        return "vec3 metallumLabPbrTangentNormalV1(vec3 geometricNormal, vec2 encodedXY, "
                + "vec3 viewPosition, vec2 duvdx, vec2 duvdy) {\n"
                + "    vec3 dpdx = dFdx(viewPosition), dpdy = dFdy(viewPosition);\n"
                + "    if (!metallumLabPbrHasNormalV1) return geometricNormal;\n"
                + "    float uvScale = max(max(abs(duvdx.x), abs(duvdx.y)), "
                + "max(abs(duvdy.x), abs(duvdy.y)));\n"
                + "    float positionScale = max(max(max(abs(dpdx.x), abs(dpdx.y)), abs(dpdx.z)), "
                + "max(max(abs(dpdy.x), abs(dpdy.y)), abs(dpdy.z)));\n"
                + "    if (uvScale < 1.0e-20 || positionScale < 1.0e-20 || isnan(uvScale) "
                + "|| isinf(uvScale) || isnan(positionScale) || isinf(positionScale)) "
                + "return geometricNormal;\n"
                + "    duvdx /= uvScale; duvdy /= uvScale;\n"
                + "    dpdx /= positionScale; dpdy /= positionScale;\n"
                + "    float determinant = duvdx.x * duvdy.y - duvdx.y * duvdy.x;\n"
                + "    if (abs(determinant) < 1.0e-6 || isnan(determinant) || isinf(determinant)) "
                + "return geometricNormal;\n"
                + "    vec3 tangent = (dpdx * duvdy.y - dpdy * duvdx.y) / determinant;\n"
                + "    tangent -= geometricNormal * dot(geometricNormal, tangent);\n"
                + "    float tangentLength = dot(tangent, tangent);\n"
                + "    if (tangentLength < 1.0e-10 || isnan(tangentLength) || isinf(tangentLength)) "
                + "return geometricNormal;\n"
                + "    tangent *= inversesqrt(tangentLength);\n"
                + "    vec3 bitangent = (dpdy * duvdx.x - dpdx * duvdy.x) / determinant;\n"
                + "    bitangent -= geometricNormal * dot(geometricNormal, bitangent);\n"
                + "    bitangent -= tangent * dot(tangent, bitangent);\n"
                + "    float bitangentLength = dot(bitangent, bitangent);\n"
                + "    if (bitangentLength < 1.0e-10 || isnan(bitangentLength) || isinf(bitangentLength)) "
                + "return geometricNormal;\n"
                + "    bitangent *= inversesqrt(bitangentLength);\n"
                + "    vec2 xy = encodedXY * 2.0 - 1.0;\n"
                + "    vec3 tangentNormal = normalize(vec3(xy.x, xy.y, "
                + "sqrt(max(1.0 - dot(xy, xy), 0.0))));\n"
                + "    vec3 mapped = tangent * tangentNormal.x + bitangent * tangentNormal.y "
                + "+ geometricNormal * tangentNormal.z;\n"
                + "    float mappedLength = dot(mapped, mapped);\n"
                + "    return mappedLength > 1.0e-10 && !isnan(mappedLength) && !isinf(mappedLength) "
                + "? mapped * inversesqrt(mappedLength) : geometricNormal;\n"
                + "}\n"
                + "void metallumApplyLabPbrSpecularV1(inout MetallumSurfaceMaterialV1 material, "
                + "vec4 specular, vec3 albedo) {\n"
                + "    uint fallbackKind = material.kind;\n"
                + "    float smoothness = clamp(specular.r, 0.0, 1.0);\n"
                + "    float labPbrRoughness = clamp(1.0 - smoothness, 0.045, 1.0);\n"
                + "    int f0Code = int(round(clamp(specular.g, 0.0, 1.0) * 255.0));\n"
                + "    bool metal = f0Code >= 230;\n"
                + "    bool transparentPolicy = fallbackKind == METALLUM_SURFACE_WATER_V1"
                + " || fallbackKind == METALLUM_SURFACE_GLASS_V1;\n"
                + "    material.metalness = metal && !transparentPolicy ? 1.0 : 0.0;\n"
                + "    if (!metal || !transparentPolicy) material.dielectricF0 = metal ? 0.04"
                + " : clamp(float(f0Code) / 255.0, 0.0, 0.90);\n"
                + "    material.labPbrMetalF0 = vec3(-1.0);\n"
                + "    if (metal && !transparentPolicy && f0Code >= 230 && f0Code <= 237) {\n"
                + "        material.labPbrMetalF0 = metallumLabPbrMetalF0V1(f0Code) * albedo;\n"
                + "    }\n"
                + "    if (metal && !transparentPolicy && (f0Code < 230 || f0Code > 237)) "
                + "        material.labPbrMetalF0 = albedo;\n"
                + "    material.kind = transparentPolicy ? fallbackKind : metal\n"
                + "            ? METALLUM_SURFACE_METAL_V1 : smoothness > 0.65\n"
                + "                    ? METALLUM_SURFACE_SMOOTH_DIELECTRIC_V1\n"
                + "                    : METALLUM_SURFACE_DIELECTRIC_V1;\n"
                + "    int porosityCode = int(round(clamp(specular.b, 0.0, 1.0) * 255.0));\n"
                + "    float porosity = porosityCode <= 64 ? float(porosityCode) / 64.0 : 0.0;\n"
                + "    float wetPorosity = porosity * material.wetness;\n"
                + "    float wetFilm = material.wetness * (1.0 - porosity);\n"
                + "    material.roughness = mix(labPbrRoughness, min(labPbrRoughness, 0.14), wetFilm);\n"
                + "    material.wetAlbedoScale *= mix(1.0, 0.78, wetPorosity);\n"
                + "    if (fallbackKind != METALLUM_SURFACE_WATER_V1) {\n"
                + "        material.specularScale = mix(1.0, 0.95, wetFilm)"
                + " * mix(1.0, 0.72, wetPorosity);\n"
                + "    }\n"
                + "    material.reactiveWeight = max(material.reactiveWeight, "
                + "smoothness * 0.12);\n"
                + "}\n";
    }

    private static String patchF0AndDefaults(String source) {
        String defaultAnchor = "    material.kind = kind;";
        if (!source.contains(defaultAnchor)) return null;
        String patched = source.replace(defaultAnchor,
                defaultAnchor + "\n                material.labPbrMetalF0 = vec3(-1.0);");
        String f0Start = "    vec3 dielectric = vec3(material.dielectricF0);\n"
                + "    dielectric = mix(dielectric, vec3(0.025), material.wetness);\n"
                + "    return clamp(mix(dielectric, albedo, material.metalness), vec3(0.0), vec3(0.98));";
        if (!patched.contains(f0Start)) return null;
        String f0Replacement = "    vec3 dielectric = vec3(material.dielectricF0);\n"
                + "    dielectric = mix(dielectric, vec3(0.025), material.wetness);\n"
                + "    vec3 fallbackF0 = mix(dielectric, albedo, material.metalness);\n"
                + "    return clamp(min(material.labPbrMetalF0.r, 0.0) < 0.0\n"
                + "            ? fallbackF0 : material.labPbrMetalF0, vec3(0.0), vec3(0.98));";
        patched = patched.replace(f0Start, f0Replacement);
        String helperAnchor = "void metallumApplyLabPbrSpecularV1(";
        String metalHelper = "vec3 metallumLabPbrMetalF0V1(int code) {\n"
                + "    if (code == 230) return vec3(0.5312, 0.5124, 0.4958); // iron\n"
                + "    if (code == 231) return vec3(0.9442, 0.7761, 0.3734); // gold\n"
                + "    if (code == 232) return vec3(0.9123, 0.9139, 0.9197); // aluminum\n"
                + "    if (code == 233) return vec3(0.5556, 0.5545, 0.5548); // chrome\n"
                + "    if (code == 234) return vec3(0.9260, 0.7209, 0.5042); // copper\n"
                + "    if (code == 235) return vec3(0.6325, 0.6259, 0.6415); // lead\n"
                + "    if (code == 236) return vec3(0.6788, 0.6424, 0.5884); // platinum\n"
                + "    return vec3(0.9620, 0.9495, 0.9221); // silver\n"
                + "}\n";
        if (!patched.contains(helperAnchor)) return null;
        return patched.replace(helperAnchor, metalHelper + helperAnchor);
    }

    /** Applies material AO to diffuse ambient/GI and indirect reflection while preserving direct sun. */
    private static String patchIndirectAo(String source) {
        // The specular environment term is indirect; its separate GGX sun term remains unoccluded.
        Pattern lookup = Pattern.compile("(?m)^(\\s*)vec3 reflectedEnvironment = metallumEnvironmentLookupV1\\(\\R"
                + "\\s*reflectedDirection, normal, material\\.roughness"
                + "(?:, waterCelestialShape)?\\);");
        Matcher lookupMatcher = lookup.matcher(source);
        StringBuffer lookupPatched = new StringBuffer();
        int lookupCount = 0;
        while (lookupMatcher.find()) {
            lookupCount++;
            String replacement = lookupMatcher.group() + "\n" + lookupMatcher.group(1)
                    + "reflectedEnvironment *= metallumLabPbrAmbientOcclusionV1;";
            lookupMatcher.appendReplacement(lookupPatched, Matcher.quoteReplacement(replacement));
        }
        lookupMatcher.appendTail(lookupPatched);
        if (lookupCount == 0) return null;
        source = lookupPatched.toString();

        // G6's ambient field has already been composed when this adapter runs. AO affects the
        // ambient fallback and the incoming diffuse GI together; the directional sun is added later.
        String giFallback = "vec3 metallumGiFallbackAmbient = max("
                + "metallumEnvironment.ambientRadiance.rgb, vec3(0.0));";
        if (source.contains(giFallback)) {
            source = source.replace(giFallback,
                    "vec3 metallumGiFallbackAmbient = max(metallumEnvironment.ambientRadiance.rgb, "
                            + "vec3(0.0)) * metallumLabPbrAmbientOcclusionV1;");
            // The carrier varying name is versioned and generated by the GI patcher.
            String incomingPrefix = "vec3 metallumGiIncomingAmbient = max(";
            int incomingStart = source.indexOf(incomingPrefix);
            int incomingEnd = incomingStart < 0 ? -1 : source.indexOf(';', incomingStart);
            if (incomingStart < 0 || incomingEnd < 0) return null;
            source = source.substring(0, incomingEnd)
                    + " * metallumLabPbrAmbientOcclusionV1" + source.substring(incomingEnd);
        } else {
            String ambient = "vec3 diffuse = max(metallumEnvironment.ambientRadiance.rgb, vec3(0.0));";
            if (!source.contains(ambient)) return null;
            source = source.replace(ambient,
                    "vec3 diffuse = max(metallumEnvironment.ambientRadiance.rgb, vec3(0.0)) "
                            + "* metallumLabPbrAmbientOcclusionV1;");
        }
        String fullSky = "* (skyOcclusion * hemisphere * skyShadow);";
        String ambientSky = "* (skyOcclusion * hemisphere);";
        if (source.contains(fullSky)) {
            source = source.replace(fullSky,
                    "* (skyOcclusion * hemisphere * skyShadow * metallumLabPbrAmbientOcclusionV1);");
        } else if (source.contains(ambientSky)) {
            source = source.replace(ambientSky,
                    "* (skyOcclusion * hemisphere * metallumLabPbrAmbientOcclusionV1);");
        } else {
            return null;
        }
        // Keep these anchors in the contract: source transforms must still include the receiver
        // environment term and sampler byte decoding before this helper is accepted.
        if (!source.contains("metallumEvaluateMaterialEnvironmentV1(")
                && !source.contains("metallumEvaluateGeometryMaterialEnvironmentV1(")) return null;
        return source;
    }

    /** Keep the geometric normal for CSM and local voxel-ray receiver offsets. */
    private static String patchShadowReceiverNormals(String source) {
        source = source.replaceAll("receiverWorldNormal\\s*=\\s*mat3\\(metallumVoxelShadow\\.worldFromView\\)"
                        + "\\s*\\*\\s*normal;",
                "receiverWorldNormal = mat3(metallumVoxelShadow.worldFromView) * (metallumLabPbrHasNormalV1"
                        + " ? metallumLabPbrGeometricNormalV1 : normal);");
        source = source.replace("metallumSunVisibilityV1(viewPosition, normal)",
                "metallumSunVisibilityV1(viewPosition, metallumLabPbrHasNormalV1"
                        + " ? metallumLabPbrGeometricNormalV1 : normal)");
        if (!source.contains("metallumEvaluateClusteredDirectV1(")
                || !source.contains("metallumLabPbrGeometricNormalV1")) return null;
        return source;
    }
}
