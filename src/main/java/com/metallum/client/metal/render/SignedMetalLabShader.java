package com.metallum.client.metal.render;

/** External lab shader adapter. Call only after the existing Geometry and G6 fragment patches.
 * No installed renderer calls this class. Exact counterfactual subset: opaque neutral metals.
 * Metal body retention is independent of firstHit, so body/late diffuse need no second shade.
 */
final class SignedMetalLabShader {
    private SignedMetalLabShader() {}
    public static final String MARKER="METALLUM_METAL_DELTA_PROTOTYPE_V1";
    private static String once(String source,String from,String to) {
        int at=source.indexOf(from);
        if(at<0 || source.indexOf(from,at+from.length())>=0)throw new IllegalArgumentException("missing/repeated exact producer anchor: "+from);
        return source.substring(0,at)+to+source.substring(at+from.length());
    }
    /** Every admitted covering fragment writes conservative zero/unknown, including early returns.
     * PSO attachments2/3 must overwrite (never blend), and discarded fragments write nothing.
     * Unsupported shaders are refused instead of leaving an unclassified covering draw.
     */
    public static String coveringZero(String source) {
        if(java.util.regex.Pattern.compile("layout\\s*\\([^)]*\\blocation\\s*=\\s*[23]\\b").matcher(source).find())
            throw new IllegalArgumentException("sidecar attachment already owned");
        String declarations="\n// "+MARKER+"\nlayout(location = 2) out vec4 metallumMetalDelta;\nlayout(location = 3) out uint metallumMetalGuide;\n";
        source=once(source,"void main(",declarations+"void metallumMetalOriginalMain(");
        return source+"\nvoid main() { metallumMetalDelta=vec4(0.0); metallumMetalGuide="
                +SignedMetalLabOutputs.UNKNOWN_GUIDE+"u; metallumMetalOriginalMain(); }\n";
    }
    public static String patchGeometry(String source) {
        if(!source.contains("METALLUM_GEOMETRY_REFLECTION_V1"))throw new IllegalArgumentException("requires selected Geometry source");
        source=once(source,"out vec3 bodyRetention, out vec3 displayDiagnostic)",
                "out vec3 bodyRetention, out vec3 displayDiagnostic, out vec3 metalDelta, out float metalF0)");
        source=once(source,"bodyRetention = vec3(1.0); displayDiagnostic = vec3(-1.0);",
                "bodyRetention = vec3(1.0); displayDiagnostic = vec3(-1.0); metalDelta=vec3(0.0); metalF0=-1.0;");
        source=once(source,"bool geometryReceiver = material.kind == METALLUM_SURFACE_WATER_V1",
                "vec3 metalAnalyticRadiance=reflectedEnvironment*environmentVisibility;\nfloat metalSceneShare=0.0;\nbool geometryReceiver = material.kind == METALLUM_SURFACE_WATER_V1");
        source=once(source,"float sharpSceneWeight = firstHit.a * geometrySceneShare;",
                "float sharpSceneWeight = firstHit.a * geometrySceneShare;\nmetalSceneShare=geometrySceneShare;");
        String point="vec3 result = reflectedEnvironment";
        String producer="""
            // Both metal counterfactuals use the same bodyRetention and late GI/direct albedo.
            // Capture only the replaced environment lobe; local GGX/celestial terms cancel.
            if(material.kind==METALLUM_SURFACE_METAL_V1 && material.transmission==0.0
                    && firstHit.a>0.0 && f0.r>=0.0 && f0.r<=1.0
                    && max(f0.r,max(f0.g,f0.b))-min(f0.r,min(f0.g,f0.b))<=0.00001) {
                metalDelta=opticsWeight*environmentFresnel*(1.0-material.roughness*0.48)
                        *environmentStyleWeight*material.specularScale*metalSceneShare*firstHit.a
                        *(firstHit.rgb-metalAnalyticRadiance);
                metalF0=f0.r;
            }
            """;
        // Only the generated Geometry environment has this result expression in the selected source.
        int function=source.indexOf("vec3 metallumEvaluateGeometryMaterialEnvironmentV1(");
        if(function<0)throw new IllegalArgumentException("Geometry environment missing");
        int compose=source.indexOf(point,function);
        if(compose<0)throw new IllegalArgumentException("Geometry final composition missing");
        source=source.substring(0,compose)+producer+source.substring(compose);
        source=once(source,"vec3 metallumGeometryDisplayV2 = vec3(-1.0);",
                "vec3 metallumGeometryDisplayV2 = vec3(-1.0);\nvec3 metallumMetalDeltaRadiance=vec3(0.0);\nfloat metallumMetalF0=-1.0;");
        source=once(source,"metallumGeometryBodyV2, metallumGeometryDisplayV2);",
                "metallumGeometryBodyV2, metallumGeometryDisplayV2, metallumMetalDeltaRadiance, metallumMetalF0);");
        String fog="    fragColor = _linearFog(color, v_FragDistance, metallumMaterialDecodeColor(u_FogColor), u_EnvironmentFog, u_RenderFog, fadeFactor);";
        String capture="""
            // Full-pixel final signed delta after the same fog operation, before all HDR consumers.
            // Preserve water/translucent/UNKNOWN/non-axis/colored-metal outputs as conservative zero.
            vec3 metalN=metallumGeometryRayV2.receiverNormal;
            int metalAxis=abs(metalN.x)>0.99999?0:abs(metalN.y)>0.99999?1:abs(metalN.z)>0.99999?2:-1;
            if(metallumMetalF0>=0.0 && metalAxis>=0 && color.a>=0.99999 && fragColor.a>=0.99999
                    && metallumSurfaceMaterial.transmission==0.0
                    && metallumGeometryRayV2.filterRoughness>=0.10 && metallumGeometryDisplayV2.x<0.0) {
                vec4 withoutMetal=_linearFog(vec4(color.rgb-metallumMetalDeltaRadiance,color.a),
                        v_FragDistance,metallumMaterialDecodeColor(u_FogColor),u_EnvironmentFog,u_RenderFog,fadeFactor);
                vec3 finalDelta=fragColor.rgb-withoutMetal.rgb;
                bool finiteDelta=!any(isnan(finalDelta)) && !any(isinf(finalDelta));
                // RGBA16F storage must not silently saturate or overflow signed HDR contributions.
                if(finiteDelta && all(lessThanEqual(abs(finalDelta),vec3(60000.0)))) {
                    uint face=uint(metalAxis*2+(metalN[metalAxis]<0.0?1:0));
                    uint rough=uint(round(clamp(metallumGeometryRayV2.filterRoughness,0.0,1.0)*31.0));
                    uint f0=uint(round(clamp(metallumMetalF0,0.0,1.0)*255.0));
                    metallumMetalDelta=vec4(finalDelta,1.0);
                    metallumMetalGuide=face|(rough<<3u)|(f0<<8u);
                }
            }
            """;
        source=once(source,fog,fog+"\n"+capture);
        return coveringZero(source);
    }
}
