package com.metallum.client.lighting.reflection.geometry;

/** Four fixed angular quadrature taps, one shared BVH visit budget. No stochastic/history inputs. */
public final class GeometryReflectionRoughnessFilter {
    public static final int TAPS = 4;
    public static final int NODE_BUDGET = 4096;
    private GeometryReflectionRoughnessFilter() { }

    public static double slope(final double roughness) {
        if (!Double.isFinite(roughness) || roughness < 0 || roughness > 1)
            throw new IllegalArgumentException("roughness must be finite in [0,1]");
        return Math.min(0.5, 2 * roughness * roughness);
    }
    /** World-fixed tetrahedral projection; radial RMS slope matches the previous cone width. */
    public static double[][] directions(double[] direction, double roughness) {
        double[] d=normalize(direction); double radius=slope(roughness)/Math.sqrt(2);
        double[][] rays=new double[TAPS][3];
        for(int i=0;i<TAPS;i++) {
            double[] v={i<2?1:-1,(i&1)==0?1:-1,(i==0||i==3)?1:-1};
            double projection=v[0]*d[0]+v[1]*d[1]+v[2]*d[2];
            for(int a=0;a<3;a++) rays[i][a]=d[a]+radius*(v[a]-d[a]*projection);
            rays[i]=normalize(rays[i]);
        }
        return rays;
    }
    /** Unnormalized four-lane confidence: rejected hemisphere energy stays in fallback. */
    public static double hemisphereConfidence(double[] normal, double[] direction, double[] baseDirection) {
        double[] n=normalize(normal), q=normalize(direction), d=normalize(baseDirection);
        double nq=n[0]*q[0]+n[1]*q[1]+n[2]*q[2];
        double nd=n[0]*d[0]+n[1]*d[1]+n[2]*d[2];
        return Math.max(0,Math.min(1,nq/Math.max(nd,0.001)));
    }
    private static double[] normalize(double[] v) {
        double n=Math.sqrt(v[0]*v[0]+v[1]*v[1]+v[2]*v[2]);
        if (!(n>0) || !Double.isFinite(n)) return new double[]{1,0,0};
        return new double[]{v[0]/n,v[1]/n,v[2]/n};
    }

    public static String shaderHelpers(boolean exactIdentityDiagnostic) {
        return """
                // METALLUM_GEOMETRY_ROUGH_FILTER_V5: deterministic angular filtering, no jitter/history.
                vec3 metallumGeometryFilterDirectionV5(vec3 direction, float roughness, int tap) {
                    vec3 d = metallumSafeNormalV1(direction);
                    // Raw tetrahedral signs: unit-vector normalization is folded into radius.
                    // Do not normalize the projection: zero projection at alignment is benign.
                    vec3 v = vec3(tap < 2 ? 1.0 : -1.0, (tap & 1) == 0 ? 1.0 : -1.0,
                            tap == 0 || tap == 3 ? 1.0 : -1.0);
                    vec3 projected = v - d*dot(v,d);
                    float radius = min(0.5,2.0*roughness*roughness)*0.7071067811865476;
                    return metallumSafeNormalV1(d + radius*projected);
                }
                MetallumGeometryRayV2 metallumGeometryFilterRayV5(MetallumGeometryRayV2 base, int tap) {
                    MetallumGeometryRayV2 ray = base;
                    ray.direction = metallumGeometryFilterDirectionV5(base.direction,base.filterRoughness,tap);
                    // Explicit adjacent-ray reconstruction. All implicit derivatives were captured
                    // unconditionally in prepareRay; none occur in divergent traversal/sampling.
                    ray.dxDirection = metallumGeometryFilterDirectionV5(base.direction+base.dxDirection,
                            clamp(base.filterRoughness+base.dxFilterRoughness,0.0,1.0),tap)-ray.direction;
                    ray.dyDirection = metallumGeometryFilterDirectionV5(base.direction+base.dyDirection,
                            clamp(base.filterRoughness+base.dyFilterRoughness,0.0,1.0),tap)-ray.direction;
                    return ray;
                }
                vec3 metallumGeometryFilterAlbedoV5(int t, vec3 bary, vec4 texel) {
                    return texel.rgb*(metallumGeometry.words[t+6].rgb*bary.x
                            +metallumGeometry.words[t+7].rgb*bary.y+metallumGeometry.words[t+8].rgb*bary.z);
                }
                vec3 metallumGeometryFilterFinishV5(int t, vec3 bary, MetallumGeometryRayV2 ray,
                        float distance, out vec3 sourceAlbedo, out bool valid) {
                    vec4 p0=metallumGeometry.words[t], p1=metallumGeometry.words[t+1], p2=metallumGeometry.words[t+2];
                    vec3 e1=p1.xyz-p0.xyz, e2=p2.xyz-p0.xyz;
                    vec2 uv0=metallumGeometryBiasedUvV2(metallumGeometry.words[t+3].xy,metallumGeometry.words[t+6].w);
                    vec2 uv1=metallumGeometryBiasedUvV2(metallumGeometry.words[t+4].xy,metallumGeometry.words[t+7].w);
                    vec2 uv2=metallumGeometryBiasedUvV2(metallumGeometry.words[t+5].xy,metallumGeometry.words[t+8].w);
                    vec4 uvLight=metallumGeometry.words[t+3]*bary.x+metallumGeometry.words[t+4]*bary.y+metallumGeometry.words[t+5]*bary.z;
                    uvLight.xy=uv0*bary.x+uv1*bary.y+uv2*bary.z;
                    vec2 du,dv; valid=metallumGeometryFootprintV2(ray,e1,e2,distance,uv1-uv0,uv2-uv0,du,dv);
                    sourceAlbedo=vec3(0.0); if (!valid) return vec3(0.0);
                    // Only winning opaque candidates reach atlas/color/source-light evaluation.
                    vec4 texel=metallumGeometrySourceSampleV3(uvLight.xy,du,dv,metallumGeometry.words[t+8].w);
                    sourceAlbedo=metallumGeometryFilterAlbedoV5(t,bary,texel);
                    vec3 hitWorldNormal=metallumSafeNormalV1(cross(e1,e2));
                    if(dot(hitWorldNormal,ray.direction)>0.0)hitWorldNormal=-hitWorldNormal;
                    vec3 hitNormal=transpose(mat3(metallumVoxelShadow.worldFromView))*hitWorldNormal;
                    float sky=clamp(uvLight.w/(240.0/256.0),0.0,1.0), block=clamp(uvLight.z/(240.0/256.0),0.0,1.0);
                    vec3 light=max(metallumEnvironment.ambientRadiance.rgb,vec3(0.0))
                            +max(metallumEnvironment.skyIrradiance.rgb,vec3(0.0))*sky*0.318309886
                            +max(metallumEnvironment.directionalRadiance.rgb,vec3(0.0))*sky
                            *max(dot(hitNormal,metallumEnvironment.directionAndFlags.xyz),0.0)+vec3(block*0.35);
                    return sourceAlbedo*max(light,vec3(p1.w));
                }
                vec4 metallumGeometryFilteredTraceV5(MetallumGeometryRayV2 base, bool water,
                        out vec4 rawHit, out vec3 sourceAlbedo) {
                    // Water, near-perfect optics and exact identity diagnostics retain the delivered ray.
                    if (water || base.filterRoughness <= 0.045 || ${POINT_DIAGNOSTIC})
                        return metallumGeometryTraceV1(base,rawHit,sourceAlbedo);
                    rawHit=vec4(-1.0,0.0,0.0,2.0); sourceAlbedo=vec3(0.0);
                    if(metallumGeometry.words[0].w<0.5)return vec4(0.0);
                    vec3 directions[4], dxDirections[4], dyDirections[4];
                    float nearest[4], overlayDistance[4], hemisphereConfidence[4];
                    int winner[4]; vec3 baryWinner[4], overlayRadiance[4]; bool laneValid[4];
                    for(int tap=0;tap<4;tap++) {
                        MetallumGeometryRayV2 tapRay=metallumGeometryFilterRayV5(base,tap);
                        directions[tap]=tapRay.direction; dxDirections[tap]=tapRay.dxDirection; dyDirections[tap]=tapRay.dyDirection;
                        // Do not reflect an invalid direction back into the receiver hemisphere.
                        // As a tap approaches the horizon its scene share continuously becomes fallback.
                        hemisphereConfidence[tap]=clamp(dot(base.receiverNormal,directions[tap])
                                /max(dot(base.receiverNormal,base.direction),0.001),0.0,1.0);
                        float coverageStatus=2.0;
                        nearest[tap]=hemisphereConfidence[tap]>0.0
                                ?metallumGeometryCoverageV1(base.origin,directions[tap],coverageStatus):0.0;
                        winner[tap]=-1; baryWinner[tap]=vec3(0.0); overlayDistance[tap]=1.0e20;
                        overlayRadiance[tap]=vec3(0.0); laneValid[tap]=nearest[tap]>0.0;
                    }
                    int node=0, nodeCount=int(metallumGeometry.words[1].x), triBase=int(metallumGeometry.words[1].y);
                    bool complete=false;
                    // One packet budget total. Four independent4096-loop traces are forbidden.
                    for(int visits=0;visits<4096;visits++) {
                        if(node>=nodeCount){complete=true;break;}
                        int n=METALLUM_GEOMETRY_HEADER_VECTORS+node*3; vec4 lo=metallumGeometry.words[n],hi=metallumGeometry.words[n+1];
                        bool inside[4]; bool anyInside=false;
                        for(int tap=0;tap<4;tap++) {
                            inside[tap]=laneValid[tap]&&metallumGeometryBoxV1(base.origin,directions[tap],lo.xyz,hi.xyz,nearest[tap]+0.002);
                            anyInside=anyInside||inside[tap];
                        }
                        if(!anyInside){node=int(lo.w);continue;}
                        int first=int(hi.w),count=int(metallumGeometry.words[n+2].x);
                        if(first>=0)for(int leaf=0;leaf<4;leaf++) {
                            if(leaf>=count)break;
                            int t=triBase+(first+leaf)*9;
                            vec4 p0=metallumGeometry.words[t],p1=metallumGeometry.words[t+1],p2=metallumGeometry.words[t+2];
                            vec3 e1=p1.xyz-p0.xyz,e2=p2.xyz-p0.xyz;
                            bool overlay=(int(metallumGeometry.words[t+8].w)&1)!=0;
                            for(int tap=0;tap<4;tap++) {
                                if(!inside[tap]||!laneValid[tap])continue;
                                vec3 d=directions[tap],h=cross(d,e2),s=base.origin-p0.xyz,q=cross(s,e1);
                                float det=dot(e1,h);if(abs(det)<1.0e-7)continue;
                                float u=dot(s,h)/det,v=dot(d,q)/det,distance=dot(e2,q)/det;
                                if(u<0.0||v<0.0||u+v>1.0||distance<=0.001||distance>nearest[tap]+0.002)continue;
                                vec3 bary=vec3(1.0-u-v,u,v);
                                vec2 uv0=metallumGeometryBiasedUvV2(metallumGeometry.words[t+3].xy,metallumGeometry.words[t+6].w);
                                vec2 uv1=metallumGeometryBiasedUvV2(metallumGeometry.words[t+4].xy,metallumGeometry.words[t+7].w);
                                vec2 uv2=metallumGeometryBiasedUvV2(metallumGeometry.words[t+5].xy,metallumGeometry.words[t+8].w);
                                vec2 uv=uv0*bary.x+uv1*bary.y+uv2*bary.z,du,dv;
                                MetallumGeometryRayV2 tapRay=base;
                                tapRay.direction=directions[tap];tapRay.dxDirection=dxDirections[tap];tapRay.dyDirection=dyDirections[tap];
                                if(!metallumGeometryFootprintV2(tapRay,e1,e2,distance,uv1-uv0,uv2-uv0,du,dv)) {
                                    laneValid[tap]=false;winner[tap]=-1;continue;
                                }
                                if(p0.w>0.0||overlay) {
                                    vec4 texel=metallumGeometrySourceSampleV3(uv,du,dv,metallumGeometry.words[t+8].w);
                                    if(texel.a<p0.w)continue; // Original cutout threshold and same traversal.
                                    if(overlay) {
                                        if(distance<overlayDistance[tap]+0.002) {
                                            overlayDistance[tap]=distance;
                                            overlayRadiance[tap]=metallumGeometryFilterAlbedoV5(t,bary,texel)*p1.w*texel.a;
                                        }
                                        continue; // Emission overlay never terminates a ray.
                                    }
                                }
                                winner[tap]=t;baryWinner[tap]=bary;nearest[tap]=distance;
                            }
                        }
                        node++;
                    }
                    if(!complete){rawHit.w=2.0;return vec4(0.0);} // No partially proven packet hit on budget exhaustion.
                    vec3 sum=vec3(0.0),albedoSum=vec3(0.0); float hitConfidence=0.0;
                    for(int tap=0;tap<4;tap++) {
                        if(winner[tap]<0||!laneValid[tap])continue;
                        vec3 albedo;bool valid;MetallumGeometryRayV2 tapRay=base;
                        tapRay.direction=directions[tap];tapRay.dxDirection=dxDirections[tap];tapRay.dyDirection=dyDirections[tap];
                        vec3 radiance=metallumGeometryFilterFinishV5(winner[tap],baryWinner[tap],tapRay,nearest[tap],albedo,valid);
                        if(!valid)continue;
                        if(abs(overlayDistance[tap]-nearest[tap])<0.002)radiance+=overlayRadiance[tap];
                        sum+=max(radiance,vec3(0.0))*hemisphereConfidence[tap];
                        albedoSum+=albedo*hemisphereConfidence[tap];hitConfidence+=hemisphereConfidence[tap];
                    }
                    // Missing/unknown taps keep their share of analytic fallback; never renormalize
                    // them into a fabricated sky hit. Equal radiance preserves energy exactly.
                    if(hitConfidence==0.0)return vec4(0.0);
                    sourceAlbedo=albedoSum/hitConfidence;
                    rawHit.w=1.0; // Aggregate coverage only; exact ID/UV diagnostics bypass this packet.
                    return vec4(sum/hitConfidence,hitConfidence*0.25);
                }
                """.replace("${POINT_DIAGNOSTIC}",Boolean.toString(exactIdentityDiagnostic))
                .replace("METALLUM_GEOMETRY_HEADER_VECTORS",Integer.toString(GeometryReflectionBvh.HEADER_VECTORS));
    }
}
