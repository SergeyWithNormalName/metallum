package com.metallum.client.lighting.reflection.geometry;

import com.metallum.client.lighting.water.WaterSkyReflectionShader;

/** World-space reflection queries and composition for Sodium terrain. */
public final class GeometryReflectionShader {
    private GeometryReflectionShader() {}
    private static final String OLD = "metallumEvaluateMaterialEnvironmentV1";
    private static final String NEW = "metallumEvaluateGeometryMaterialEnvironmentV1";
    private static final String QUERY_TEMPLATE = """
        // METALLUM_GEOMETRY_REFLECTION_V1: buffer slot 11 is distinct from planar texture 11.
        layout(std430, binding = 11) readonly buffer MetallumGeometryReflectionV1 {
            vec4 words[];
        } metallumGeometry;

        layout(std430, binding = 10) readonly buffer MetallumGeometryRegionalGuardsV1 {
            vec4 words[];
        } metallumGeometryGuards;

        #if METALLUM_GEOMETRY_DYNAMIC_ENABLED
        layout(std430, binding = 9) readonly buffer MetallumGeometryDynamicModelsV1 {
            vec4 words[];
        } metallumGeometryModels;
        #endif

        #if METALLUM_GEOMETRY_PLANAR_BASE
        layout(std430, binding = 8) readonly buffer MetallumPlanarGeometryBaseV1 {
            vec4 planeAndUvScale;
        } metallumPlanarGeometryBase;
        #endif

        // Borrowed active entity/chest atlas; never sample chest UV from the block atlas.
        layout(binding = 5) uniform sampler2D metallumChestAtlasV1;

        struct MetallumGeometryRayV2 {
            vec3 origin; vec3 direction; vec3 receiverNormal;
            vec3 dxOrigin; vec3 dyOrigin; vec3 dxDirection; vec3 dyDirection;
            float puddleCoverage; float filterRoughness; float dxFilterRoughness; float dyFilterRoughness;
            float waterRain; float waterReceiver; float waterSurfaceUp; float waterWarpStability;
        };
        vec3 metallumWaterTraceNormalV1(vec3 normal, vec3 surfaceNormal, vec3 viewDirection, float waveWeight) {
            // A wave tilt of half the view elevation can turn the reflected ray into the water.
            // Limit the tangent of the tilt so a top-surface ray stays above the geometric plane.
            float viewUp = clamp(dot(surfaceNormal, viewDirection), 0.0, 1.0);
            float maxSlope = 0.95 * viewUp / (1.0 + sqrt(max(0.0, 1.0 - viewUp * viewUp)));
            float normalUp = dot(normal, surfaceNormal);
            vec3 slope = (normal - surfaceNormal * normalUp) * (waveWeight / max(normalUp, 0.001));
            float scale = min(1.0, maxSlope / max(length(slope), 0.000001));
            return metallumSafeNormalV1(surfaceNormal + slope * scale);
        }
        // Called once unconditionally for all lanes, before receiver admission.
        MetallumGeometryRayV2 metallumGeometryPrepareRayV2(vec3 viewPosition, vec3 viewDirection,
                vec3 normal, vec3 geometricNormal, MetallumSurfaceMaterialV1 material) {
            mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
            vec3 worldNormal = metallumSafeNormalV1(worldFromView * normal);
            MetallumGeometryRayV2 ray;
            ray.receiverNormal = worldNormal;
            ray.waterReceiver = material.kind == METALLUM_SURFACE_WATER_V1 ? 1.0 : 0.0;
            ray.waterSurfaceUp = (worldFromView * geometricNormal).y;
            // Derivatives are evaluated before divergent receiver/mirror admission.
            // Suppress subpixel normal variation instead of moving a distant shoreline
            // through multiple mirror texels as the camera travels.
            float normalFootprint = length(dFdx(worldNormal)) + length(dFdy(worldNormal));
            ray.waterWarpStability = 1.0 - smoothstep(0.02, 0.12, normalFootprint);
            ray.waterRain = metallumEnvironment.materialContract.x == 2u
                    ? clamp(metallumEnvironment.materialWeatherAndTime.x, 0.0, 1.0) : 0.0;
            vec3 reflectionNormal = normal;
            vec3 departureNormal = worldNormal;
            if (ray.waterReceiver > 0.5 && ray.waterSurfaceUp > 0.90) {
                // Filter unresolved waves only for world tracing. Lighting and refraction keep
                // the shading normal. The normal offset follows the geometric surface.
                reflectionNormal = metallumWaterTraceNormalV1(
                        normal, geometricNormal, viewDirection, ray.waterWarpStability);
                departureNormal = worldFromView * geometricNormal;
            }
            ray.direction = metallumSafeNormalV1(worldFromView * reflect(-viewDirection, reflectionNormal));
            ray.origin = vec3(metallumVoxelShadow.cameraBlockAndFlags.xyz - ivec3(metallumGeometry.words[0].xyz))
                    + metallumVoxelShadow.cameraFractionAndMinTrans.xyz + worldFromView * viewPosition
                    + departureNormal * 0.025 + ray.direction * 0.015;
            ray.dxOrigin = dFdx(ray.origin); ray.dyOrigin = dFdy(ray.origin);
            ray.dxDirection = dFdx(ray.direction); ray.dyDirection = dFdy(ray.direction);
            vec2 receiverWorldXZ = metallumComputeWorldPosXZV1(viewPosition);
            ray.puddleCoverage = metallumGeometryPuddleCoverageV5(material, receiverWorldXZ);
            ray.filterRoughness = metallumGeometryPuddleRoughnessV5(material.roughness, ray.puddleCoverage);
            ray.dxFilterRoughness = dFdx(ray.filterRoughness); ray.dyFilterRoughness = dFdy(ray.filterRoughness);
            return ray;
        }
        #if METALLUM_GEOMETRY_PLANAR_BASE
        float metallumWaterMirrorWeightV1(vec3 viewPosition, float surfaceUp) {
            vec2 planeAndValid = metallumPlanarGeometryBase.planeAndUvScale.xy;
            if (planeAndValid.y < 0.5 || surfaceUp <= 0.90) return 0.0;
            mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
            float planeRelativeY = planeAndValid.x - float(metallumVoxelShadow.cameraBlockAndFlags.y)
                    - metallumVoxelShadow.cameraFractionAndMinTrans.y;
            float heightError = abs((worldFromView * viewPosition).y - planeRelativeY);
            // Still water vertices can dip at the shore. Blend into the world query
            // only near the boundary of the captured plane or on inclined faces.
            return (1.0 - smoothstep(0.045, 0.14, heightError))
                    * smoothstep(0.90, 0.98, surfaceUp);
        }
        vec2 metallumWaterMirrorUvV1(vec2 screenUv, vec3 normal, float warpStability) {
            mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
            vec3 flatNormal = transpose(worldFromView) * vec3(0.0, 1.0, 0.0);
            vec2 waveOffset = (normal.xy - flatNormal.xy) * (0.012 * warpStability);
            return vec2(0.5) + (screenUv + waveOffset - vec2(0.5))
                    * metallumPlanarGeometryBase.planeAndUvScale.zw;
        }
        float metallumWaterMirrorFootprintWeightV1(vec2 uv, vec2 radiusInTexels, vec2 extent) {
            // Coverage of the filter footprint is distinct from the captured alpha.
            // Within the padded view the screen boundary never affects reflection strength.
            vec2 margin = min(uv, vec2(1.0) - uv) * extent - radiusInTexels - vec2(0.5);
            return smoothstep(0.0, 1.0, min(margin.x, margin.y));
        }
        vec4 metallumSampleWaterMirrorV1(vec2 uv, vec2 radius) {
            // Filtering the premultiplied target keeps clear pixels from darkening silhouettes.
            vec4 reflected = textureLod(metallumPlanarReflection, uv + radius, 0.0)
                    + textureLod(metallumPlanarReflection, uv - radius, 0.0)
                    + textureLod(metallumPlanarReflection, uv + vec2(radius.x, -radius.y), 0.0)
                    + textureLod(metallumPlanarReflection, uv + vec2(-radius.x, radius.y), 0.0);
            // The center tap keeps the body of a thin silhouette while the outer four
            // integrate its edges over a slightly wider footprint.
            return reflected * 0.18 + textureLod(metallumPlanarReflection, uv, 0.0) * 0.28;
        }
        #endif
        int metallumGeometryEntityLayerV1(int flags) {
            return ((flags >> METALLUM_MODEL_LAYER_SHIFT) & METALLUM_MODEL_LOW_LAYER_MASK)
                 | ((flags >> METALLUM_MODEL_HIGH_LAYER_SHIFT) & METALLUM_MODEL_HIGH_LAYER_MASK);
        }
        vec2 metallumGeometryBiasedUvV2(vec2 uv, float encodedFlags) {
            int flags = int(encodedFlags);
            if ((flags & 8) != 0) return uv; // Already sprite-mapped entity UV; no Sodium block bias.
            if ((flags & (64 | 256)) != 0) return uv; // Coarse representatives have no per-vertex shrink signs.
            return uv + vec2((flags & 2) != 0 ? 1.0 : -1.0,
                    (flags & 4) != 0 ? 1.0 : -1.0) * u_TexCoordShrink;
        }
        bool metallumGeometryFootprintV2(MetallumGeometryRayV2 ray, vec3 e1, vec3 e2,
                float distance, vec2 uv1, vec2 uv2, out vec2 du, out vec2 dv) {
            vec3 plane = cross(e1,e2);
            float denom = dot(plane,ray.direction);
            float g11 = dot(e1,e1), g12 = dot(e1,e2), g22 = dot(e2,e2);
            float gram = dot(plane,plane); // Equivalent Gram determinant, stable for thin triangles.
            du = vec2(0.0); dv = vec2(0.0);
            if (abs(denom) < 1.0e-7 || gram <= 1.0e-20) return false;
            vec3 a = ray.dxOrigin + distance*ray.dxDirection;
            vec3 b = ray.dyOrigin + distance*ray.dyDirection;
            a -= ray.direction * (dot(plane,a)/denom);
            b -= ray.direction * (dot(plane,b)/denom);
            vec2 auv = vec2(dot(a,e1)*g22-dot(a,e2)*g12,
                    dot(a,e2)*g11-dot(a,e1)*g12)/gram;
            vec2 buv = vec2(dot(b,e1)*g22-dot(b,e2)*g12,
                    dot(b,e2)*g11-dot(b,e1)*g12)/gram;
            du = uv1*auv.x + uv2*auv.y;
            dv = uv1*buv.x + uv2*buv.y;
            return !any(isnan(du)) && !any(isinf(du)) && !any(isnan(dv)) && !any(isinf(dv));
        }
        vec4 metallumGeometrySampleV2(vec2 uv, vec2 du, vec2 dv) {
            vec2 footprint = max(sqrt(du*du+dv*dv), vec2(1.0e-20));
            vec4 nearestColor = sampleNearest(u_BlockTex,uv,u_TexelSize,du,dv,footprint);
            if (!u_UseRGSS) return nearestColor; // Existing helper linearizes its textureGrad tap.
            float maxTexelSize = max(footprint.x,footprint.y);
            float minPixelSize = min(u_TexelSize.x,u_TexelSize.y);
            float blendFactor = smoothstep(minPixelSize,minPixelSize*2.0,maxTexelSize);
            float effectiveDerivative = sqrt(length(du)*length(dv));
            float mipLevel = max(0.0,log2(max(effectiveDerivative,1.0e-20)/minPixelSize));
            const vec2 offsets[4] = vec2[](vec2(0.125,0.375),vec2(-0.125,-0.375),
                    vec2(0.375,-0.125),vec2(-0.375,0.125));
            vec4 rgss = vec4(0.0);
            for (int i=0;i<4;i++) {
                rgss += metallumMaterialDecodeColor(textureLod(u_BlockTex,uv+offsets[i]*u_TexelSize,mipLevel));
            }
            return mix(nearestColor,rgss*0.25,blendFactor);
        }
        vec4 metallumGeometrySourceSampleV3(vec2 uv, vec2 du, vec2 dv, float flags, ivec2 logicalExtent) {
            if ((int(flags) & 8) != 0)
                return metallumMaterialDecodeColor(textureGrad(metallumChestAtlasV1,uv,du,dv));
            // Fully coarse faces and deliberate voxel proxies carry representative atlas UVs.
            if ((int(flags) & (64 | 256)) != 0)
                return metallumMaterialDecodeColor(textureLod(u_BlockTex,uv,0.0));
            return metallumGeometrySampleV2(uv,du,dv); // Existing terrain sampler/RGSS unchanged.
        }
        vec4 metallumGeometrySourceSampleV3(vec2 uv, vec2 du, vec2 dv, float flags) {
            return metallumGeometrySourceSampleV3(uv,du,dv,flags,ivec2(0));
        }
        vec4 metallumGeometrySourceLod0V1(vec2 uv, float flags, ivec2 logicalExtent) {
            if ((int(flags) & 8) != 0)
                return metallumMaterialDecodeColor(textureLod(metallumChestAtlasV1,uv,0.0));
            return metallumMaterialDecodeColor(textureLod(u_BlockTex,uv,0.0));
        }
        bool metallumGeometryIntervalV1(vec3 o, vec3 d, vec3 lo, vec3 hi, float limit, out float entry) {
            bvec3 parallel = equal(d, vec3(0.0));
            entry = 0.0;
            if (any(greaterThan(mix(vec3(0.0), max(lo-o, o-hi), parallel), vec3(0.0)))) return false;
            vec3 safeD = mix(d, vec3(1.0), parallel);
            vec3 a = (lo - o) / safeD, b = (hi - o) / safeD;
            vec3 lower = mix(min(a,b), vec3(0.0), parallel);
            vec3 upper = mix(max(a,b), vec3(limit), parallel);
            entry = max(max(lower.x, lower.y), max(lower.z, 0.0));
            return min(min(upper.x, upper.y), min(upper.z, limit)) >= entry;
        }
        bool metallumGeometryBoxV1(vec3 o, vec3 d, vec3 lo, vec3 hi, float limit) {
            float entry;
            // The triangle test and slabs round differently at thin or grazing bounds.
            // Expand the acceleration bounds only; uncertainty extents stay exact.
            vec3 margin = max(abs(lo), abs(hi)) * 2.5e-7 + vec3(1.0e-6);
            return metallumGeometryIntervalV1(o,d,lo-margin,hi+margin,limit,entry);
        }
        ivec3 metallumGeometryRayAxesV1(vec3 d) {
            vec3 magnitude = abs(d);
            int k = magnitude.x >= magnitude.y ? 0 : 1;
            if (magnitude.z > magnitude[k]) k = 2;
            int i = (k + 1) % 3, j = (i + 1) % 3;
            return d[k] < 0.0 ? ivec3(j,i,k) : ivec3(i,j,k);
        }
        float metallumGeometryEdgeV1(vec2 a, vec2 b) {
            // Oppositely ordered shared endpoints must yield exactly opposite signs.
            // Contracting one of these two products into the subtraction breaks that.
            precise float edge = a.x * b.y - a.y * b.x;
            return edge;
        }
        bool metallumGeometryTriangleV1(vec3 o, ivec3 axes, vec3 shear, vec3 p0, vec3 p1, vec3 p2,
                bool frontOnly, out float distance, out vec3 bary) {
            vec3 a = p0-o, b = p1-o, c = p2-o;
            vec2 ax = fma(-shear.xy, vec2(a[axes.z]), vec2(a[axes.x],a[axes.y]));
            vec2 bx = fma(-shear.xy, vec2(b[axes.z]), vec2(b[axes.x],b[axes.y]));
            vec2 cx = fma(-shear.xy, vec2(c[axes.z]), vec2(c[axes.x],c[axes.y]));
            vec3 edge = vec3(metallumGeometryEdgeV1(cx,bx), metallumGeometryEdgeV1(ax,cx),
                    metallumGeometryEdgeV1(bx,ax));
            float determinant = edge.x + edge.y + edge.z;
            if (determinant == 0.0 || (frontOnly && determinant < 0.0)
                    || (any(lessThan(edge,vec3(0.0))) && any(greaterThan(edge,vec3(0.0))))) return false;
            bary = edge / determinant;
            distance = dot(bary,vec3(a[axes.z],b[axes.z],c[axes.z])) * shear.z;
            return distance > 0.001;
        }
        bool metallumGeometryDynamicReadyV1() {
            #if METALLUM_GEOMETRY_DYNAMIC_ENABLED
            return metallumGeometryModels.words[0].w >= 0.5
                    && all(equal(metallumGeometryModels.words[0].xyz, metallumGeometry.words[0].xyz));
            #else
            return false;
            #endif
        }
        vec4 metallumGeometrySourceWordV1(int index, bool modelPacket) {
            #if METALLUM_GEOMETRY_DYNAMIC_ENABLED
            if (modelPacket) return metallumGeometryModels.words[index];
            #endif
            return metallumGeometry.words[index];
        }
        bool metallumGeometryMayFillMirrorV1(MetallumGeometryRayV2 ray) {
            if (metallumGeometry.words[0].w < 0.5 || metallumGeometry.words[1].x < 1.0) return false;
            int root = METALLUM_GEOMETRY_HEADER_VECTORS;
            return metallumGeometryBoxV1(ray.origin, ray.direction, metallumGeometry.words[root].xyz,
                    metallumGeometry.words[root + 1].xyz, METALLUM_GEOMETRY_MAX_DISTANCE + 0.002);
        }
        const int metallumGeometryModelFlagsV1 = METALLUM_GEOMETRY_SUPPLEMENTAL_FLAGS;

        bool metallumGeometryMayReflectModelV1(MetallumGeometryRayV2 ray) {
            if (metallumGeometry.words[0].w < 0.5) return false;
            if (metallumGeometryDynamicReadyV1() && metallumGeometrySourceWordV1(1, true).x > 0.0) {
                int root = METALLUM_GEOMETRY_HEADER_VECTORS;
                if (metallumGeometryBoxV1(ray.origin, ray.direction, metallumGeometrySourceWordV1(root, true).xyz,
                        metallumGeometrySourceWordV1(root + 1, true).xyz, METALLUM_GEOMETRY_MAX_DISTANCE)) return true;
            }
            int nodeCount = int(metallumGeometry.words[1].x);
            int node = 0;
            for (int visits = 0; visits < 128; visits++) {
                if (node >= nodeCount) return false;
                int n = METALLUM_GEOMETRY_HEADER_VECTORS + node * 3;
                vec4 leaf = metallumGeometry.words[n + 2];
                vec4 lower = metallumGeometry.words[n], upper = metallumGeometry.words[n + 1];
                if (leaf.y < 0.5 || !metallumGeometryBoxV1(ray.origin, ray.direction,
                        lower.xyz, upper.xyz, METALLUM_GEOMETRY_MAX_DISTANCE)) {
                    node = int(lower.w);
                    continue;
                }
                if (leaf.x > 0.0) return true;
                node++;
            }
            // When the cheap traversal cannot rule out a model, use the exact query.
            return true;
        }

        bool metallumGeometryHitModelV1(vec4 rawHit) {
            int triangle = int(rawHit.x);
            if (triangle >= METALLUM_GEOMETRY_MODEL_HIT_BASE) return true;
            if (triangle < 0 || triangle >= int(metallumGeometry.words[1].z)) return false;
            int triBase = int(metallumGeometry.words[1].y);
            int flags = int(metallumGeometry.words[triBase + triangle * 9 + 8].w);
            return (flags & metallumGeometryModelFlagsV1) != 0;
        }

        // Sparse BVH query: no per-source/per-cell scan in a fragment. Format is the existing flag32 ABI.
        bool metallumGeometryRegionalUnknownV1(vec3 o, vec3 d, float limit, out float entry) {
            entry = limit;
            if (metallumGeometryGuards.words[0].w < 0.5) return false;
            if (any(notEqual(ivec3(metallumGeometryGuards.words[0].xyz), ivec3(metallumGeometry.words[0].xyz)))) {
                entry = 0.0; return true; // A wrong backing transform cannot certify a hit.
            }
            int count = int(metallumGeometryGuards.words[1].x);
            int triBase = int(metallumGeometryGuards.words[1].y);
            int node = 0; bool found = false;
            for (int visits = 0; visits < count && node < count; visits++) {
                int n = METALLUM_GEOMETRY_HEADER_VECTORS + node * 3;
                vec4 lo = metallumGeometryGuards.words[n], hi = metallumGeometryGuards.words[n + 1];
                if (!metallumGeometryBoxV1(o,d,lo.xyz,hi.xyz,entry)) {
                    int escape = int(lo.w);
                    if (escape <= node || escape > count) break;
                    node = escape;
                    continue;
                }
                int first=int(hi.w), leaves=int(metallumGeometryGuards.words[n+2].x);
                if (first >= 0) for (int leaf=0;leaf<4;leaf++) {
                    if (leaf >= leaves) break;
                    int t=triBase+(first+leaf)*9;
                    float hit;
                    if (metallumGeometryIntervalV1(o,d,metallumGeometryGuards.words[t].xyz,
                            metallumGeometryGuards.words[t+1].xyz,entry,hit)) {
                        entry=min(entry,hit);found=true;
                        if(entry<=0.0)return true;
                    }
                }
                node++;
            }
            if (node >= count) return found;
            entry=0.0;return true; // An invalid guard escape cannot certify an interval.
        }
        // Stop at the first unknown section or at the finite boundary. Never label it sky.
        float metallumGeometryCoverageV1(vec3 o, vec3 d, out float status) {
            ivec3 cell = ivec3(floor(o / 16.0));
            ivec3 stepCell = ivec3(sign(d));
            vec3 next = vec3(METALLUM_GEOMETRY_MAX_DISTANCE + 1.0);
            for (int axis = 0; axis < 3; axis++) {
                // At a starting boundary the cell behind the ray has no positive-length interval.
                if (stepCell[axis] < 0 && o[axis] == float(cell[axis]) * 16.0) cell[axis]--;
                if (stepCell[axis] != 0) {
                    next[axis] = (float(cell[axis] + max(stepCell[axis], 0)) * 16.0 - o[axis]) / d[axis];
                }
            }
            float travelled = 0.0;
            status = 3.0; // RANGE_LIMIT
            for (int i = 0; i < METALLUM_GEOMETRY_MAX_COVERAGE_STEPS; i++) {
                if (any(lessThan(cell, ivec3(0))) || cell.x >= METALLUM_GEOMETRY_WIDTH_XZ
                        || cell.y >= METALLUM_GEOMETRY_WIDTH_Y || cell.z >= METALLUM_GEOMETRY_WIDTH_XZ) return travelled;
                int key = cell.x + METALLUM_GEOMETRY_WIDTH_XZ * (cell.y + METALLUM_GEOMETRY_WIDTH_Y * cell.z);
                if (metallumGeometry.words[2 + key / 4][key % 4] < 0.5) { status = 2.0; return travelled; }
                float edge = min(next.x, min(next.y, next.z));
                if (edge > METALLUM_GEOMETRY_MAX_DISTANCE) return METALLUM_GEOMETRY_MAX_DISTANCE;
                // Advance all tied axes; diagonal boundaries must not visit an unrelated cell.
                bvec3 crossAxis = equal(next, vec3(edge));
                for (int axis = 0; axis < 3; axis++) if (crossAxis[axis]) {
                    cell[axis] += stepCell[axis];
                    next[axis] = (float(cell[axis] + max(stepCell[axis], 0)) * 16.0 - o[axis]) / d[axis];
                }
                travelled = max(edge, 0.0);
            }
            status = 2.0; return travelled;
        }
        vec4 metallumGeometryTraceV1(MetallumGeometryRayV2 ray, out vec4 rawHit, out vec3 sourceAlbedo) {
            sourceAlbedo = vec3(0.0);
            rawHit = vec4(-1.0, 0.0, 0.0, 2.0); // ID, biased UV, UNKNOWN
            if (metallumGeometry.words[0].w < 0.5) return vec4(0.0);
            mat3 worldFromView = mat3(metallumVoxelShadow.worldFromView);
            vec3 origin = ray.origin, direction = ray.direction;
            float coverageStatus;
            float nearest = metallumGeometryCoverageV1(origin, direction, coverageStatus);
            rawHit.w = coverageStatus;
            if (nearest <= 0.0) return vec4(0.0);
            vec3 radiance = vec3(0.0);
            float regionalEntry;
            bool regionalUnknown = metallumGeometryRegionalUnknownV1(origin,direction,nearest,regionalEntry);
            if(regionalUnknown) {
                nearest=min(nearest,regionalEntry);rawHit.w=2.0;
                if(nearest<=0.0)return vec4(0.0);
            }
            bool found = false, unknownNearest = regionalUnknown;
            ivec3 axes = metallumGeometryRayAxesV1(direction);
            vec3 shear = vec3(direction[axes.x], direction[axes.y], 1.0) / direction[axes.z];
            // The model packet uses the terrain storage transform and shares terrain coverage,
            // occluders and uncertainty. The second pass can only improve the first hit.
            for (int packet = 0; packet < 2; packet++) {
                bool modelPacket = packet == 1;
                if (modelPacket && !metallumGeometryDynamicReadyV1()) break;
                vec4 metadata = metallumGeometrySourceWordV1(1, modelPacket);
                int nodeCount = int(metadata.x), triBase = int(metadata.y);
                int node = 0;
                vec3 overlayRadiance = vec3(0.0);
                float overlayDistance = 1.0e20;
                int enabledArrayLayers = modelPacket ? int(metallumGeometrySourceWordV1(2, true).x) : 0;
                // Packed BVH traversal advances at least one node per iteration.
                for (int visits = 0; visits < nodeCount && node < nodeCount; visits++) {
                    int n = METALLUM_GEOMETRY_HEADER_VECTORS + node * 3;
                    vec4 lo = metallumGeometrySourceWordV1(n, modelPacket);
                    vec4 hi = metallumGeometrySourceWordV1(n + 1, modelPacket);
                    if (!metallumGeometryBoxV1(origin, direction, lo.xyz, hi.xyz, nearest + 0.002)) {
                        int escape = int(lo.w);
                        if (escape <= node || escape > nodeCount) break;
                        node = escape;
                        continue;
                    }
                    int first = int(hi.w), count = int(metallumGeometrySourceWordV1(n + 2, modelPacket).x);
                    if (first >= 0) for (int leaf = 0; leaf < 4; leaf++) {
                        if (leaf >= count) break;
                        int t = triBase + (first + leaf) * 9;
                        vec4 p0 = metallumGeometrySourceWordV1(t, modelPacket);
                        vec4 p1 = metallumGeometrySourceWordV1(t + 1, modelPacket);
                        vec4 p2 = metallumGeometrySourceWordV1(t + 2, modelPacket);
                        vec4 tint2 = metallumGeometrySourceWordV1(t + 8, modelPacket);
                        int sourceFlags = int(tint2.w);
                        if (modelPacket && (sourceFlags & 512) != 0
                                && (enabledArrayLayers & (1 << metallumGeometryEntityLayerV1(sourceFlags))) == 0) continue;
                        // The immutable guard header can suppress stale captured models without
                        // disabling the terrain/chest packet or sampling obsolete model textures.
                        if (!modelPacket && (sourceFlags & METALLUM_MODEL_SOURCE_FLAG) != 0) {
                            int modelMask = int(metallumGeometryGuards.words[1].z);
                            int modelBit = (sourceFlags & METALLUM_LOCAL_PLAYER_FLAG) != 0
                                    ? METALLUM_SUPPRESS_LOCAL_PLAYER : METALLUM_SUPPRESS_OTHER_MODELS;
                            if ((modelMask & modelBit) != 0) continue;
                        }
                        if ((sourceFlags & 32) != 0) {
                            float entry;
                            if (metallumGeometryIntervalV1(origin,direction,p0.xyz,p1.xyz,nearest,entry)) {
                                // Nearer validated geometry can still win later; ties remain conservative UNKNOWN.
                                nearest = min(nearest,entry); found = false; unknownNearest = true;
                                sourceAlbedo = vec3(0.0); rawHit = vec4(-1.0,0.0,0.0,2.0);
                                if (entry <= 0.0) return vec4(0.0); // Origin inside uncertainty cannot claim any source hit.
                            }
                            continue; // No triangle determinant/footprint/atlas sampling for this record.
                        }
                        float distance;
                        vec3 bary;
                        if (!metallumGeometryTriangleV1(origin,axes,shear,p0.xyz,p1.xyz,p2.xyz,
                                (sourceFlags & 16) != 0,distance,bary) || distance > nearest + 0.002) continue;
                        if (unknownNearest && distance >= nearest) continue;
                        if (ray.waterReceiver > 0.5 && distance < 0.20) continue;
                        bool overlay = (sourceFlags & 1) != 0;
                        // Never replace a certified hit with a farther one. On exact ties
                        // retain the first accepted hit in traversal order; terrain wins
                        // a coplanar tie against the independent dynamic packet.
                        if (!overlay && (distance > nearest || (found && distance == nearest))) continue;
                        vec3 e1 = p1.xyz - p0.xyz, e2 = p2.xyz - p0.xyz;
                        vec4 uvLight0 = metallumGeometrySourceWordV1(t + 3, modelPacket);
                        vec4 uvLight1 = metallumGeometrySourceWordV1(t + 4, modelPacket);
                        vec4 uvLight2 = metallumGeometrySourceWordV1(t + 5, modelPacket);
                        vec4 tint0 = metallumGeometrySourceWordV1(t + 6, modelPacket);
                        vec4 tint1 = metallumGeometrySourceWordV1(t + 7, modelPacket);
                        vec4 uvLight = uvLight0 * bary.x + uvLight1 * bary.y + uvLight2 * bary.z;
                        vec2 uv0 = metallumGeometryBiasedUvV2(uvLight0.xy, tint0.w);
                        vec2 uv1 = metallumGeometryBiasedUvV2(uvLight1.xy, tint1.w);
                        vec2 uv2 = metallumGeometryBiasedUvV2(uvLight2.xy, tint2.w);
                        uvLight.xy = uv0 * bary.x + uv1 * bary.y + uv2 * bary.z;
                        vec2 du, dv;
                        bool footprintValid = metallumGeometryFootprintV2(
                                ray,e1,e2,distance,uv1-uv0,uv2-uv0,du,dv);
                        // A wider footprint softens opaque terrain detail in water while cutouts,
                        // overlays and models keep the original coverage and atlas sampling.
                        if (footprintValid && ray.waterReceiver > 0.5 && p0.w <= 0.0
                                && (sourceFlags & (1 | 8 | 512)) == 0) {
                            float distanceResponse = smoothstep(2.0, 24.0, distance);
                            float footprintScale = mix(1.0, mix(2.0, 3.0, ray.waterRain), distanceResponse);
                            du *= footprintScale; dv *= footprintScale;
                        }
                        // A failed derivative calculation changes sampling only, never whether a
                        // proven opaque intersection exists. Cutouts still test actual alpha.
                        ivec2 logicalExtent = ivec2(0);
                        if (modelPacket && (sourceFlags & 512) != 0) {
                            int layer = metallumGeometryEntityLayerV1(sourceFlags);
                            logicalExtent = ivec2(metallumGeometrySourceWordV1(
                                    METALLUM_MODEL_LAYER_EXTENT_BASE + layer, true).xy);
                        }
                        vec4 texel = footprintValid
                                ? metallumGeometrySourceSampleV3(uvLight.xy, du, dv, tint2.w, logicalExtent)
                                : metallumGeometrySourceLod0V1(uvLight.xy, tint2.w, logicalExtent);
                        if (texel.a < p0.w) continue; // Cutout rejection continues the same traversal.
                        vec3 tint = tint0.rgb * bary.x + tint1.rgb * bary.y + tint2.rgb * bary.z;
                        vec3 albedo = texel.rgb * tint; // Both atlas taps and each vertex tint are already linear.
                        if (overlay) {
                            if (distance < overlayDistance) { overlayDistance = distance; overlayRadiance = albedo * p1.w * texel.a; }
                            continue;
                        }
                        vec3 hitWorldNormal = metallumSafeNormalV1(cross(e1, e2));
                        if (dot(hitWorldNormal, direction) > 0.0) hitWorldNormal = -hitWorldNormal;
                        vec3 hitNormal = transpose(worldFromView) * hitWorldNormal;
                        float sky = clamp(uvLight.w / (240.0 / 256.0), 0.0, 1.0);
                        float block = clamp(uvLight.z / (240.0 / 256.0), 0.0, 1.0);
                        // One source bounce: original albedo/tint/AO, vanilla light coordinates and
                        // current celestial environment. Clustered/GI source shading is outside v1.
                        vec3 light = max(metallumEnvironment.ambientRadiance.rgb, vec3(0.0))
                                + max(metallumEnvironment.skyIrradiance.rgb, vec3(0.0)) * sky * 0.318309886
                                + max(metallumEnvironment.directionalRadiance.rgb, vec3(0.0))
                                * sky * max(dot(hitNormal, metallumEnvironment.directionAndFlags.xyz), 0.0)
                                + vec3(block * 0.35);
                        radiance = albedo * max(light, vec3(p1.w));
                        nearest = distance; found = true; unknownNearest = false; sourceAlbedo = albedo;
                        // rawHit.w carries diagnostic tier only; physics consumes firstHit/sourceAlbedo.
                        float hitTier;
                        if ((sourceFlags & 256) != 0) hitTier = 257.0; // deliberately thickened 4-block proxy
                        else if ((sourceFlags & 64) != 0) hitTier = 65.0; // fully coarse
                        else if ((sourceFlags & 128) != 0) hitTier = 129.0; // transition
                        else {
                            vec3 hitPosition = origin + direction * distance;
                            vec3 anchor = vec3(METALLUM_GEOMETRY_ANCHOR_X, METALLUM_GEOMETRY_ANCHOR_Y,
                                    METALLUM_GEOMETRY_ANCHOR_Z);
                            float anchorDistance = length(hitPosition - anchor);
                            hitTier = anchorDistance >= METALLUM_GEOMETRY_COARSE_DISTANCE ? 6.0
                                    : (anchorDistance >= METALLUM_GEOMETRY_TRANSITION_DISTANCE ? 5.0 : 1.0);
                        }
                        float hitId = p2.w + (modelPacket ? float(METALLUM_GEOMETRY_MODEL_HIT_BASE) : 0.0);
                        rawHit = vec4(hitId, uvLight.xy, hitTier); // HIT ID, UV, detailed/transition/coarse tier.
                    }
                    node++;
                }
                if (node < nodeCount) {
                    rawHit = vec4(-1.0,0.0,0.0,2.0); // An invalid source escape leaves the closest hit unproven.
                    sourceAlbedo = vec3(0.0);
                    return vec4(0.0);
                }
                bool hitInPacket = (rawHit.x >= float(METALLUM_GEOMETRY_MODEL_HIT_BASE)) == modelPacket;
                if (found && hitInPacket && abs(overlayDistance - nearest) < 0.002) radiance += overlayRadiance;
            }
            return found ? vec4(max(radiance, vec3(0.0)), 1.0) : vec4(0.0);
        }
        """;

    private static final String QUERY = QUERY_TEMPLATE
            .replace("METALLUM_MODEL_SOURCE_FLAG", Integer.toString(GeometryReflectionModelSourceCompiler.MODEL_SOURCE_FLAG))
            .replace("METALLUM_LOCAL_PLAYER_FLAG", Integer.toString(GeometryReflectionModelSourceCompiler.LOCAL_PLAYER_SOURCE_FLAG))
            .replace("METALLUM_MODEL_LAYER_SHIFT", Integer.toString(GeometryReflectionEntityTextureArray.LAYER_SHIFT))
            .replace("METALLUM_MODEL_HIGH_LAYER_SHIFT", Integer.toString(GeometryReflectionEntityTextureArray.HIGH_LAYER_SHIFT))
            .replace("METALLUM_MODEL_LOW_LAYER_MASK", Integer.toString(GeometryReflectionEntityTextureArray.LOW_LAYER_MASK))
            .replace("METALLUM_MODEL_HIGH_LAYER_MASK", Integer.toString(GeometryReflectionEntityTextureArray.HIGH_LAYER_MASK))
            .replace("METALLUM_MODEL_LAYER_EXTENT_BASE", Integer.toString(GeometryReflectionDynamicModels.LAYER_EXTENT_HEADER_VECTOR))
            .replace("METALLUM_GEOMETRY_DYNAMIC_ENABLED", GeometryReflectionDynamicModels.active() ? "1" : "0")
            .replace("METALLUM_SUPPRESS_LOCAL_PLAYER", Integer.toString(GeometryReflectionRegionalProtection.SUPPRESS_LOCAL_PLAYER))
            .replace("METALLUM_SUPPRESS_OTHER_MODELS", Integer.toString(GeometryReflectionRegionalProtection.SUPPRESS_OTHER_MODELS))
            .replace("METALLUM_GEOMETRY_WIDTH_XZ", Integer.toString(GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS))
            .replace("METALLUM_GEOMETRY_WIDTH_Y", Integer.toString(GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS))
            .replace("METALLUM_GEOMETRY_HEADER_VECTORS", Integer.toString(GeometryReflectionBvh.HEADER_VECTORS))
            .replace("METALLUM_GEOMETRY_MODEL_HIT_BASE", Integer.toString(GeometryReflectionBvh.MAX_TRIANGLES))
            .replace("METALLUM_GEOMETRY_SUPPLEMENTAL_FLAGS", Integer.toString(GeometryReflectionBvh.SUPPLEMENTAL_SOURCE_FLAGS))
            .replace("METALLUM_GEOMETRY_MAX_DISTANCE", Float.toString(GeometryReflectionRangeConfig.MAX_DISTANCE_BLOCKS))
            .replace("METALLUM_GEOMETRY_ANCHOR_X", Float.toString(GeometryReflectionRangeConfig.ANCHOR_X))
            .replace("METALLUM_GEOMETRY_ANCHOR_Y", Float.toString(GeometryReflectionRangeConfig.ANCHOR_Y))
            .replace("METALLUM_GEOMETRY_ANCHOR_Z", Float.toString(GeometryReflectionRangeConfig.ANCHOR_Z))
            .replace("METALLUM_GEOMETRY_TRANSITION_DISTANCE", Float.toString(GeometryReflectionRangeConfig.FAR_SIMPLIFICATION_START_FROM_ANCHOR))
            .replace("METALLUM_GEOMETRY_COARSE_DISTANCE", Float.toString(GeometryReflectionRangeConfig.FAR_SIMPLIFICATION_FULL_FROM_ANCHOR))
            .replace("METALLUM_GEOMETRY_MAX_COVERAGE_STEPS", Integer.toString(GeometryReflectionRangeConfig.MAX_COVERAGE_STEPS));

    public static String redirectCalls(String directBlock) {
        if (!GeometryReflectionRuntime.layoutEnabled()) return directBlock;
        String admission = "    if (metallumTaggedL8Surface || metallumRainyL8Surface) {\n";
        int begin = directBlock.indexOf(admission);
        int resolved = directBlock.indexOf("        bool metallumIntrinsicMaterialOptics =", begin);
        if (begin < 0 || resolved < 0) throw new IllegalStateException("geometry material preparation anchor missing");
        // Resolve once for all lanes so final animated-ray derivatives are outside admission.
        String material = directBlock.substring(begin + admission.length(), resolved);
        String preparation = """
                    MetallumGeometryRayV2 metallumGeometryRayV2 = metallumGeometryPrepareRayV2(
                            metallumLightingPosition, metallumSafeNormalV1(-metallumLightingPosition),
                            metallumWaterWaveNormal, metallumDirectNormal, metallumSurfaceMaterial);
                    vec3 metallumGeometryDisplayV2 = vec3(-1.0);
                """;
        if (reducedWaterPassEnabled()) {
            preparation += """
                    metallumGeometryRayV2.waterReducedDepthSlope =
                            vec2(dFdx(gl_FragCoord.z), dFdy(gl_FragCoord.z));
                    #ifdef METALLUM_WATER_REDUCED_CAPTURE
                    if (metallumLighting.extentAndClusterCap.x > 0u) {
                        if (metallumSurfaceMaterial.kind != METALLUM_SURFACE_WATER_V1) discard;
                        fragColor = metallumCaptureReducedWaterV1(metallumGeometryRayV2);
                        return;
                    }
                    #endif
                    """;
        }
        if (distantSsrEnabled() && reducedWaterPassEnabled()) {
            preparation = replaceOnce(preparation, "metallumCaptureReducedWaterV1(metallumGeometryRayV2)",
                    "metallumCaptureReducedWaterV1(metallumGeometryRayV2, metallumLightingPosition)");
        }
        if (GeometryReflectionTraceDiagnostic.ENABLED) preparation +=
                "    metallumImageAdmissionV1(metallumGeometryRayV2, metallumSurfaceMaterial.kind, "
                        + "metallumTaggedL8Surface || metallumRainyL8Surface);\n";
        String result = directBlock.substring(0, begin) + material + preparation
                + admission + directBlock.substring(resolved);
        String call = "            color.rgb += metallumMaterialOpticsWeight\n"
                + "                    * " + OLD + "(\n"
                + "                    metallumLightingPosition, metallumDirectNormal,\n"
                + "                    metallumVanillaAlbedo, metallumSkyVisibility,\n"
                + "                    metallumSurfaceMaterial);\n";
        String replacement = """
                            vec3 metallumGeometryBodyV2;
                            vec3 metallumGeometryEnvironmentV2 = metallumEvaluateGeometryMaterialEnvironmentV1(
                                    metallumLightingPosition, metallumDirectNormal,
                                    metallumVanillaAlbedo, metallumSkyVisibility, metallumSurfaceMaterial,
                                    metallumGeometryRayV2, metallumMaterialOpticsWeight,
                                    metallumGeometryBodyV2, metallumGeometryDisplayV2);
                """;
        replacement += sharedWaterOptics() ? """
                            if (metallumSurfaceMaterial.kind == METALLUM_SURFACE_WATER_V1) {
                                metallumApplyWaterBodyV2(color, metallumPreparedAlbedo,
                                        metallumGeometryEnvironmentV2, metallumGeometryBodyV2.r,
                                        metallumWaterTop, metallumSkyVisibility);
                            } else {
                                color.rgb *= metallumGeometryBodyV2;
                                metallumPreparedAlbedo *= metallumGeometryBodyV2;
                            }
                """ : """
                            color.rgb *= metallumGeometryBodyV2;
                            metallumPreparedAlbedo *= metallumGeometryBodyV2;
                            if (metallumSurfaceMaterial.kind == METALLUM_SURFACE_WATER_V1) {
                                color.a = clamp(1.0 - (1.0 - color.a) * metallumGeometryBodyV2.r, 0.0, 1.0);
                            }
                """;
        replacement += "            color.rgb += metallumMaterialOpticsWeight * metallumGeometryEnvironmentV2;\n";
        if (!result.contains(call)) throw new IllegalStateException("geometry one-trace composition anchor missing");
        result = result.replace(call, replacement);
        String diffuseGate = "            float metallumDiffuseWeight =\n"
                + "                    (1.0 - metallumSurfaceMaterial.metalness * 0.52)\n"
                + "                    * (1.0 - metallumSurfaceMaterial.transmission);\n";
        int diffuseAt = result.indexOf(diffuseGate);
        if (diffuseAt < 0 || result.indexOf(diffuseGate, diffuseAt + diffuseGate.length()) >= 0)
            throw new IllegalStateException("geometry conductor diffuse anchor missing or repeated");
        // The common body factor owns metalness/Fresnel once for both vanilla and late diffuse.
        // Preserve the canonical gate for every other material, including artistic water.
        result = result.substring(0, diffuseAt) + diffuseGate
                + "            if (metallumSurfaceMaterial.kind == METALLUM_SURFACE_METAL_V1) {\n"
                + "                metallumDiffuseWeight = 1.0 - metallumSurfaceMaterial.transmission;\n"
                + "            }\n" + result.substring(diffuseAt + diffuseGate.length());
        if (debugMode() != 0) {
            int fog = result.indexOf("    fragColor = _linearFog(");
            if (fog < 0) throw new IllegalStateException("geometry display anchor missing");
            result = result.substring(0,fog) + "    if (metallumGeometryDisplayV2.x >= 0.0) { color.rgb = metallumGeometryDisplayV2; color.a = 1.0; }\n"
                    + result.substring(fog);
        }
        String fogOutput = "    fragColor = _linearFog(color, v_FragDistance, "
                + "metallumMaterialDecodeColor(u_FogColor), u_EnvironmentFog, "
                + "u_RenderFog, fadeFactor);";
        if (distantSsrProof()) {
            result = replaceOnce(result, fogOutput, fogOutput + """

                    if (metallumGeometryDisplayV2.y > 0.5) {
                        fragColor = vec4(metallumGeometryDisplayV2, 1.0);
                    }
                    """);
        }
        return result;
    }
    static int debugMode() {
        // Display overrides belong to the clone diagnostic, never an ordinary launch property.
        if (!"1".equals(System.getenv("METALLUM_GEOMETRY_DIAGNOSTIC"))) return 0;
        return switch (System.getProperty("metallum.geometry_reflection_debug", "off")) {
            case "uv" -> 1; case "id" -> 2; case "status" -> 3;
            case "albedo" -> 4; case "radiance" -> 5; case "coefficient" -> 6; case "body" -> 7;
            case "lod" -> 8;
            case "status-reasons" -> 9;
            case "receipts" -> 0;
            default -> 0;
        };
    }

    private static final boolean REDUCED_WATER_PASS =
            Boolean.getBoolean("metallum.reflection.water.reducedPass");

    public static boolean reducedWaterPassEnabled() {
        return REDUCED_WATER_PASS
                && GeometryReflectionRuntime.pagedTerrainEnabled()
                && !GeometryReflectionTraceDiagnostic.ENABLED
                && debugMode() == 0;
    }

    public static boolean distantSsrEnabled() {
        return Boolean.parseBoolean(System.getProperty("metallum.reflection.water.distantSsr", "true"))
                && GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL
                && GeometryReflectionRuntime.pagedTerrainEnabled()
                && !GeometryReflectionTraceDiagnostic.ENABLED && debugMode() == 0;
    }

    private static boolean sharedWaterOptics() {
        return GeometryReflectionRuntime.pagedTerrainEnabled()
                && debugMode() == 0 && !GeometryReflectionTraceDiagnostic.ENABLED;
    }

    private static boolean distantSsrProof() {
        return distantSsrEnabled() && Boolean.getBoolean("metallum.reflection.water.distantSsrProof");
    }

    private static String installReducedWaterCapture(String query, boolean depthSamplerAvailable) {
        query = replaceOnce(query, "vec4 metallumGeometryTraceV1(MetallumGeometryRayV2 ray,",
                """
                #ifdef METALLUM_WATER_REDUCED_CAPTURE
                float metallumWaterHitDistance;
                float metallumWaterHitFace;
                #endif
                vec4 metallumGeometryTraceV1(MetallumGeometryRayV2 ray,
                """.stripTrailing());
        query = replaceOnce(query, "rawHit = vec4(hitId, uvLight.xy, hitTier);",
                """
                rawHit = vec4(hitId, uvLight.xy, hitTier);
                #ifdef METALLUM_WATER_REDUCED_CAPTURE
                metallumWaterHitDistance = distance;
                metallumWaterHitFace = 0.0;
                // Keep cutouts, models and non-axial faces on the exact path.
                if (!modelPacket && p0.w <= 0.0 && hitTier == 1.0) {
                    vec3 axis = abs(hitWorldNormal);
                    if (axis.x > 0.999) metallumWaterHitFace = hitWorldNormal.x > 0.0 ? 1.0 : 2.0;
                    if (axis.y > 0.999) metallumWaterHitFace = hitWorldNormal.y > 0.0 ? 3.0 : 4.0;
                    if (axis.z > 0.999) metallumWaterHitFace = hitWorldNormal.z > 0.0 ? 5.0 : 6.0;
                }
                #endif
                """);
        String capture = """
                #ifdef METALLUM_WATER_REDUCED_CAPTURE
                vec4 metallumCaptureReducedWaterV1(MetallumGeometryRayV2 ray) {
                    const vec4 invalid = vec4(-1.0, 0.0, 0.0, 0.0);
                    if (!metallumReflectionSelectedV1() || ray.waterSurfaceUp < 0.99) return invalid;
                    // A reduced raster pixel spans a 2x2 block at final resolution.
                    ray.dxOrigin *= 0.5; ray.dyOrigin *= 0.5;
                    ray.dxDirection *= 0.5; ray.dyDirection *= 0.5;
                    ray.dxFilterRoughness *= 0.5; ray.dyFilterRoughness *= 0.5;
                    vec4 rawHit;
                    vec3 albedo;
                    metallumWaterHitFace = 0.0;
                    metallumWaterHitDistance = 0.0;
                    vec4 result = metallumGeometryTraceV1(ray, rawHit, albedo);
                    if (result.a == 0.0) {
                        return rawHit.w == 3.0 ? vec4(gl_FragCoord.z, 0.0, 0.0, 0.0) : invalid;
                    }
                    float distanceLimit = metallumWaterHitFace > 6.0 ? 511.8 : 127.9;
                    if (metallumWaterHitFace == 0.0 || metallumWaterHitDistance >= distanceLimit) return invalid;
                    uvec3 q = uvec3(clamp(round(result.rgb * 4095.0 / (1.0 + result.rgb)), 0.0, 4094.0));
                    uint packedRG = q.r | (q.g << 12u);
                    float distanceScale = metallumWaterHitFace > 6.0 ? 8.0 : 32.0;
                    uint distanceQ = clamp(uint(round(metallumWaterHitDistance * distanceScale)), 1u, 4095u);
                    uint packedBD = q.b | (distanceQ << 12u);
                    return vec4(gl_FragCoord.z, float(packedRG), float(packedBD), metallumWaterHitFace);
                }
                #endif
                """;
        if (depthSamplerAvailable && Boolean.getBoolean("metallum.reflection.water.opaqueDepth")) {
            capture = replaceOnce(capture, "// A reduced raster pixel", """
                    // Opaque depth uses reversed Z. Only reject when all 2x2 depths prove
                    // occlusion; rejected query texels remain invalid and use full Geometry.
                    ivec2 fullExtent = ivec2(metallumLighting.extentAndClusterCap.xy);
                    ivec2 source = 2 * ivec2(gl_FragCoord.xy);
                    ivec2 maxSource = fullExtent - ivec2(1);
                    if (all(equal(textureSize(metallumReflectionDepth, 0), fullExtent))
                            && all(lessThanEqual(source, maxSource))) {
                        float minOpaque = min(
                                min(texelFetch(metallumReflectionDepth, min(source, maxSource), 0).r,
                                    texelFetch(metallumReflectionDepth, min(source + ivec2(1, 0), maxSource), 0).r),
                                min(texelFetch(metallumReflectionDepth, min(source + ivec2(0, 1), maxSource), 0).r,
                                    texelFetch(metallumReflectionDepth, min(source + ivec2(1), maxSource), 0).r));
                        float nearWater = gl_FragCoord.z
                                + 0.25 * dot(abs(ray.waterReducedDepthSlope), vec2(1.0));
                        if (minOpaque > nearWater + 2.0e-6) return invalid;
                    }
                    // A reduced raster pixel""");
        }
        if (distantSsrEnabled()) {
            capture = replaceOnce(capture, "metallumCaptureReducedWaterV1(MetallumGeometryRayV2 ray)",
                    "metallumCaptureReducedWaterV1(MetallumGeometryRayV2 ray, vec3 receiver)");
            capture = replaceOnce(capture, "if (result.a == 0.0) {", """
                    if (result.a == 0.0) {
                        float screenDistance;
                        result = metallumWaterDistantSsrV1(receiver, ray, result, rawHit, screenDistance);
                        if (result.a > 0.0) {
                            metallumWaterHitDistance = screenDistance;
                            metallumWaterHitFace = 6.0 + clamp(round(result.a * 64.0), 1.0, 64.0);
                        }
                    }
                    if (result.a == 0.0) {""");
        }
        return query + capture;
    }
    public static String install(String source) {
        if (!GeometryReflectionRuntime.layoutEnabled()) return source;
        if (source == null) return null;
        int start = source.indexOf("vec3 " + OLD + "(");
        if (start < 0) throw new IllegalStateException("geometry environment anchor missing");
        int end = blockEnd(source, source.indexOf('{', start));
        String environment = source.substring(start, end).replace(OLD, NEW);
        boolean pagedTerrain = GeometryReflectionRuntime.pagedTerrainEnabled();
        // Geometry owns water composition. The paged shader needs neither legacy screen resource.
        String legacyWater = "if (material.kind == METALLUM_SURFACE_WATER_V1) {";
        if (pagedTerrain) {
            int water = environment.indexOf(legacyWater);
            if (water >= 0) {
                int waterEnd = blockEnd(environment, water + legacyWater.length() - 1);
                environment = environment.substring(0, water) + environment.substring(waterEnd);
            }
        } else {
            environment = environment.replace(legacyWater, "if (false) {");
        }
        if (WaterSkyReflectionShader.availableIn(source)) {
            environment = replaceOnce(environment, "MetallumSurfaceMaterialV1 material, out float waterBodyRetention) {",
                    "MetallumSurfaceMaterialV1 material) {");
            environment = replaceOnce(environment, "waterBodyRetention = 1.0;", "float waterBodyRetention = 1.0;");
        }
        environment = environment.replace("MetallumSurfaceMaterialV1 material) {",
                "MetallumSurfaceMaterialV1 material, MetallumGeometryRayV2 geometryRay, float opticsWeight,"
                        + " out vec3 bodyRetention, out vec3 displayDiagnostic) {");
        int entry = environment.indexOf('{') + 1;
        environment = environment.substring(0,entry) + "\nbodyRetention = vec3(1.0); displayDiagnostic = vec3(-1.0);\n"
                + "// Explicit GEOMETRY water is physical across artistic styles.\n"
                + "if (material.kind == METALLUM_SURFACE_WATER_V1 && metallumReflectionSelectedV1()) material.specularScale = 1.0;\n"
                + "// Puddle changes only this Geometry environment lobe; original diffuse wet film remains.\n"
                + "if (material.kind != METALLUM_SURFACE_WATER_V1) material.roughness = geometryRay.filterRoughness;\n"
                + environment.substring(entry);
        // Diagnostic source images still exercise the bounded world query for every receiver.
        boolean usesPlanarBase = !pagedTerrain && debugMode() == 0 && !GeometryReflectionTraceDiagnostic.ENABLED;
        String mirrorSelection = usesPlanarBase
                ? """
                    if (material.kind == METALLUM_SURFACE_WATER_V1 && metallumReflectionSelectedV1()) {
                        waterMirrorWeight = metallumWaterMirrorWeightV1(viewPosition, geometryRay.waterSurfaceUp);
                        if (waterMirrorWeight > 0.0) {
                            vec2 sceneExtent = max(vec2(metallumLighting.extentAndClusterCap.xy), vec2(1.0));
                            waterMirrorUv = metallumWaterMirrorUvV1(
                                    gl_FragCoord.xy / sceneExtent, normal, geometryRay.waterWarpStability);
                            vec2 extent = vec2(textureSize(metallumPlanarReflection, 0));
                            vec2 mirrorTexelsPerScenePixel =
                                    extent * metallumPlanarGeometryBase.planeAndUvScale.zw / sceneExtent;
                            // Gather at least the receiver's pixel footprint as the main resolution changes.
                            vec2 radiusInTexels = min(vec2(1.5), max(vec2(1.06, 1.12),
                                    0.75 * mirrorTexelsPerScenePixel) * mix(1.0, 1.24, geometryRay.waterRain));
                            waterMirrorWeight *= metallumWaterMirrorFootprintWeightV1(
                                    waterMirrorUv, radiusInTexels, extent);
                            if (waterMirrorWeight > 0.0) {
                                waterMirror = metallumSampleWaterMirrorV1(waterMirrorUv, radiusInTexels / extent);
                            }
                            // Unresolved waves should not modulate an otherwise stable shoreline.
                            float planeCosine = clamp(
                                    (mat3(metallumVoxelShadow.worldFromView) * viewDirection).y, 0.0, 1.0);
                            float waveFilter = waterMirrorWeight * (1.0 - geometryRay.waterWarpStability);
                            environmentFresnel = metallumSchlickFresnelV1(f0, mix(nDotV, planeCosine, waveFilter));
                        }
                    }
                    """
                : "";
        String addition = """
                bool geometryReceiver = material.kind == METALLUM_SURFACE_WATER_V1
                        || material.kind == METALLUM_SURFACE_METAL_V1
                        || material.kind == METALLUM_SURFACE_SMOOTH_DIELECTRIC_V1 || geometryRay.puddleCoverage > 0.0;
                vec4 rawHit = vec4(-1.0,0.0,0.0,2.0);
                vec4 firstHit = vec4(0.0);
                vec3 sourceAlbedo = vec3(0.0);
                float waterMirrorWeight = 0.0;
                vec2 waterMirrorUv = vec2(0.0);
                vec4 waterMirror = vec4(0.0);
                if (geometryReceiver) {
                """ + mirrorSelection + """
                    // The capture can be available even where it drew nothing. A transparent
                    // sample is not proof of sky. Fill it with the independent geometry query
                    // when the ray can reach its BVH; open sky outside the BVH stays cheap.
                    if (waterMirrorWeight < 1.0
                            || (waterMirror.a < 1.0 && metallumGeometryMayFillMirrorV1(geometryRay))
                            || metallumGeometryMayReflectModelV1(geometryRay)) {
                        firstHit = metallumGeometryTraceV1(geometryRay, rawHit, sourceAlbedo);
                    }
                    if (material.kind == METALLUM_SURFACE_WATER_V1) {
                        // The mirrored terrain has no models. Retain a certified nearest model
                        // from the world query without replacing mirrored terrain on a query miss.
                        if (waterMirrorWeight > 0.0
                                && !(firstHit.a > 0.0 && metallumGeometryHitModelV1(rawHit))) {
                            float mirrorShare = waterMirrorWeight * waterMirror.a;
                            float rayShare = (1.0 - mirrorShare) * firstHit.a;
                            float sceneShare = rayShare + mirrorShare;
                            vec3 sceneRadiance = rayShare * firstHit.rgb + waterMirrorWeight * waterMirror.rgb;
                            firstHit = vec4(sceneRadiance / max(sceneShare, 1.0e-5), sceneShare);
                        }
                        float waterOpenSky = smoothstep(0.20, 0.85, skyOcclusion);
                        vec3 waterSky = metallumGeometryWaterSkyReflectionV2(geometryRay.direction, reflectedEnvironment);
                        bool moonlit = (metallumEnvironment.contract.w & 2u) != 0u;
                        reflectedEnvironment = waterSky * (waterOpenSky * (moonlit ? 0.18 : 1.0));
                        MetallumWaterStyleProfileV1 waterStyle = metallumWaterStyleProfileV1();
                        bool enhancedWaterOptics = waterStyle.enhanced > 0.5
                                && waterStyle.preservesPreReflectionAppearance < 0.5;
                        float waterInscatter = metallumEnvironment.materialContract.x == 2u
                                ? metallumEnvironment.styleWaterAbsorption.w : 0.0;
                        if (!enhancedWaterOptics) {
                            reflectedEnvironment = vec3(0.0);
                        } else if (waterInscatter > 0.001) {
                            reflectedEnvironment *= mix(1.0, 0.85, waterInscatter);
                        }
                        environmentVisibility = 1.0;
                        // Keep shore reflections softer and dimmer than the scene.
                        // The shared Fresnel budget controls both specular and body transmission.
                        float viewGrazing = 1.0 - clamp(abs(dot(geometryRay.direction,
                                geometryRay.receiverNormal)), 0.0, 1.0);
                        float waterSceneShare = mix(0.82, 0.64, geometryRay.waterRain)
                                * mix(0.92, 1.0, viewGrazing);
                        vec3 waterSceneRadiance = firstHit.rgb * mix(0.76, 0.68, geometryRay.waterRain);
                        // Color the broader reflection lobe with the environment without letting
                        // bright sky raise the luminance of an object already hit by the ray.
                        const vec3 lumaWeights = vec3(0.2126, 0.7152, 0.0722);
                        float sceneLuma = dot(waterSceneRadiance, lumaWeights);
                        float skyLuma = dot(reflectedEnvironment, lumaWeights);
                        vec3 waterHaze = reflectedEnvironment * min(1.0, sceneLuma / max(skyLuma, 1.0e-4));
                        vec3 waterReflection = mix(waterHaze, waterSceneRadiance, waterSceneShare);
                        vec3 waterCelestialBody = vec3(0.0);
                        #if METALLUM_GEOMETRY_CELESTIAL_ENABLED
                        mat3 celestialWorldFromView = mat3(metallumVoxelShadow.worldFromView);
                        vec3 flatWaterNormal = metallumSafeNormalV1(
                                transpose(celestialWorldFromView) * vec3(0.0, 1.0, 0.0));
                        float celestialStyleScale = waterStyle.enhanced > 0.5
                                ? clamp(waterStyle.reflectionStrength, 0.0, 1.0) : 1.0;
                        waterCelestialBody = metallumEvaluateWaterCelestialReflectionV1(
                                viewPosition, viewDirection, normal, flatWaterNormal,
                                skyOcclusion, material.roughness)
                                * celestialStyleScale;
                        #endif
                        reflectedEnvironment = mix(
                                reflectedEnvironment + waterCelestialBody,
                                waterReflection,
                                firstHit.a);
                    } else {
                        // Delivered one-point world ray. Angular blur is deferred after the four-lane
                        // cost/quality rejection; preserve film budget and the separate pool lobe.
                        bool intrinsicSceneReceiver = material.kind == METALLUM_SURFACE_METAL_V1
                                || material.kind == METALLUM_SURFACE_SMOOTH_DIELECTRIC_V1;
                        float geometrySceneShare = intrinsicSceneReceiver
                                ? mix(metallumGeometrySharpSceneWeightV3(material),1.0,geometryRay.puddleCoverage)
                                : geometryRay.puddleCoverage;
                        float sharpSceneWeight = firstHit.a * geometrySceneShare;
                        reflectedEnvironment = mix(reflectedEnvironment * environmentVisibility,
                                firstHit.rgb, sharpSceneWeight);
                        environmentVisibility = 1.0;
                    }
                }
                """;
        if (pagedTerrain) {
            addition = replaceRange(addition, "// The capture can be available", "if (material.kind == METALLUM_SURFACE_WATER_V1) {",
                    "firstHit = metallumGeometryTraceV1(geometryRay, rawHit, sourceAlbedo);\n    ");
            addition = replaceRange(addition, "// The mirrored terrain has no models", "float waterOpenSky", "");
        }
        if (reducedWaterPassEnabled()) {
            String trace = """
                    if (material.kind != METALLUM_SURFACE_WATER_V1
                            || !metallumSampleReducedWaterV1(geometryRay, firstHit)) {
                        firstHit = metallumGeometryTraceV1(geometryRay, rawHit, sourceAlbedo);
                    }
                    """;
            addition = replaceOnce(addition,
                    "firstHit = metallumGeometryTraceV1(geometryRay, rawHit, sourceAlbedo);", trace);
        }
        boolean sharedWater = sharedWaterOptics() && WaterSkyReflectionShader.availableIn(source);
        if (sharedWater) {
            addition = replaceOnce(addition, "float waterMirrorWeight = 0.0;",
                    "float waterMirrorWeight = 0.0; float waterCoverage = 0.0;");
            addition = replaceRange(addition, "float waterOpenSky =", "vec3 waterCelestialBody =", """
                    float waterOpenSky = smoothstep(0.20, 0.85, skyOcclusion);
                    MetallumWaterStyleProfileV1 waterStyle = metallumWaterStyleProfileV1();
                    environmentVisibility = 1.0;
                    waterTerrainMask = firstHit.a;
                    """);
            addition = replaceRange(addition, "reflectedEnvironment = mix(", "} else {", """
                    vec4 waterOptics = metallumComposeWaterReflectionV2(viewPosition, normal, material.roughness,
                            waterOpenSky, firstHit, waterCelestialBody * (1.0 - firstHit.a), reflectedEnvironment);
                    reflectedEnvironment = waterOptics.rgb;
                    waterCoverage = waterOptics.a;
                    """);
        }
        if (distantSsrEnabled()) {
            addition = replaceOnce(addition, "firstHit = metallumGeometryTraceV1(geometryRay, rawHit, sourceAlbedo);", """
                    firstHit = metallumGeometryTraceV1(geometryRay, rawHit, sourceAlbedo);
                    float distantSsrDistance;
                    firstHit = metallumWaterDistantSsrV1(viewPosition, geometryRay, firstHit, rawHit, distantSsrDistance);
                    """.stripTrailing());
        }
        if (distantSsrProof()) {
            addition = replaceOnce(addition, "vec4 firstHit = vec4(0.0);",
                    "vec4 firstHit = vec4(0.0); bool distantSsrAccepted = false;");
            if (reducedWaterPassEnabled()) {
                addition = replaceOnce(addition, "metallumSampleReducedWaterV1(geometryRay, firstHit)",
                        "metallumSampleReducedWaterV1(geometryRay, firstHit, distantSsrAccepted)");
            }
            addition = replaceOnce(addition, "rawHit, distantSsrDistance);",
                    "rawHit, distantSsrDistance); distantSsrAccepted = distantSsrDistance > 0.0;");
            addition = replaceOnce(addition, "float waterOpenSky =",
                    "if (distantSsrAccepted) displayDiagnostic = vec3(0.0, 1.0, 1.0);\nfloat waterOpenSky =");
        }
        // Unit physical response for explicitly selected GEOMETRY; style roughness/tint remains.
        int styleStart = environment.indexOf("float environmentStyleWeight = ");
        int styleEnd = environment.indexOf(';',styleStart) + 1;
        String expectedStyle = "float environmentStyleWeight = material.kind == METALLUM_SURFACE_WATER_V1"
                + " ? mix(1.0, 0.92, metallumWaterStyleProfileV1().preservesPreReflectionAppearance) : 1.0;";
        if (styleStart < 0 || styleEnd <= styleStart
                || !environment.substring(styleStart,styleEnd).replaceAll("\\s+", " ").equals(expectedStyle))
            throw new IllegalStateException("geometry physical response anchor missing: "
                    + (styleStart < 0 ? "absent" : environment.substring(styleStart,Math.min(styleStart+300,environment.length()))));
        if (!sharedWater) environment = environment.substring(0,styleStart) + "float environmentStyleWeight = material.kind == METALLUM_SURFACE_WATER_V1\n"
                + "        && !metallumReflectionSelectedV1() ? mix(1.0,0.92,\n"
                + "        metallumWaterStyleProfileV1().preservesPreReflectionAppearance) : 1.0;"
                + environment.substring(styleEnd);
        String composition = """
                // Non-intrinsic wet ground traces only pools. Its body complement must fade
                // with the same coverage; an infinitesimal pool cannot suppress full diffuse.
                // A captured plane reflects sky through gaps in scene coverage. Its Fresnel
                // response remains steady as the reflected silhouette passes a pixel.
                float geometryBodyCoverage = mix(firstHit.a, 1.0, waterMirrorWeight);
                if (material.kind == METALLUM_SURFACE_WATER_V1 && metallumReflectionSelectedV1()) {
                    // A ray miss over open water still has a sky reflection. Keep its
                    // optical budget as coverage comes and goes at the edge of the field.
                    float skyCoverage = smoothstep(0.20, 0.85, skyOcclusion);
                    MetallumWaterStyleProfileV1 waterProfile = metallumWaterStyleProfileV1();
                    if (waterProfile.enhanced > 0.5 && waterProfile.preservesPreReflectionAppearance < 0.5) {
                        geometryBodyCoverage = max(geometryBodyCoverage, skyCoverage);
                    }
                } else if (material.kind != METALLUM_SURFACE_WATER_V1
                        && material.kind != METALLUM_SURFACE_METAL_V1
                        && material.kind != METALLUM_SURFACE_SMOOTH_DIELECTRIC_V1) {
                    geometryBodyCoverage *= geometryRay.puddleCoverage;
                }
                vec3 geometryCoefficient = clamp(environmentFresnel
                        * (1.0 - material.roughness * 0.48) * environmentStyleWeight
                        * material.specularScale * opticsWeight * geometryBodyCoverage, vec3(0.0), vec3(1.0));
                // Conductor diffuse is a material property, independent of bounded ray coverage.
                // Missing rough specular energy must not become a white conductor body.
                if (material.kind == METALLUM_SURFACE_METAL_V1) {
                    bodyRetention = vec3(1.0 - material.metalness)
                            * (vec3(1.0) - environmentFresnel);
                } else if (geometryBodyCoverage > 0.0) {
                    bodyRetention = vec3(1.0) - geometryCoefficient;
                    if (material.kind == METALLUM_SURFACE_WATER_V1) {
                        bodyRetention = vec3(1.0 - max(geometryCoefficient.r,
                                max(geometryCoefficient.g,geometryCoefficient.b)) * metallumWaterStyleProfileV1().reflectionBodyStrength);
                    }
                }
                if (material.kind == METALLUM_SURFACE_WATER_V1 && metallumReflectionSelectedV1()) {
                    MetallumWaterStyleProfileV1 sparkleProfile = metallumWaterStyleProfileV1();
                    if (sparkleProfile.enhanced > 0.5 && sparkleProfile.preservesPreReflectionAppearance < 0.5) {
                        vec3 toLight = metallumEnvironment.directionAndFlags.xyz;
                        float sunDotN = max(dot(normal, toLight), 0.0);
                        if (sunDotN > 0.0 && skyOcclusion > 0.12 && firstHit.a < 0.999) {
                            vec3 halfVec = metallumSafeNormalV1(viewDirection + toLight);
                            float nDotH = max(dot(normal, halfVec), 0.0);
                            float sparkleInscatter = metallumEnvironment.materialContract.x == 2u
                                    ? metallumEnvironment.styleWaterAbsorption.w : 0.0;
                            bool sparkleMoon = (metallumEnvironment.contract.w & 2u) != 0u;
                            float sparklePower = sparkleMoon
                                    ? 0.65
                                    : mix(1.4, 1.0, sparkleInscatter);
                            float sparkle = pow(nDotH, 96.0) * sparklePower;
                            float sparkleBroad = pow(nDotH, 24.0) * (sparklePower * 0.08);
                            vec3 sunColor = max(metallumEnvironment.directionalRadiance.rgb, vec3(0.0));
                            reflectedEnvironment += sunColor
                                    * ((sparkle + sparkleBroad) * skyOcclusion * (1.0 - firstHit.a));
                        }
                    }
                }
                """;
        if (sharedWater) {
            composition = replaceRange(composition, "// A ray miss over open water", "} else if", """
                    geometryBodyCoverage = waterCoverage;
                    """);
            composition = composition.substring(0, composition.indexOf(
                    "if (material.kind == METALLUM_SURFACE_WATER_V1 && metallumReflectionSelectedV1())",
                    composition.indexOf("bodyRetention = vec3(1.0) - geometryCoefficient;")));
            composition += """
                    if (material.kind == METALLUM_SURFACE_WATER_V1) {
                        bodyRetention = vec3(metallumWaterBodyRetentionV2(
                                material.roughness, environmentFresnel.r, waterCoverage));
                    }
                    """;
        }
        if (GeometryReflectionTraceDiagnostic.ENABLED) {
            addition = replaceOnce(addition, "vec3 sourceAlbedo = vec3(0.0);",
                    "vec3 sourceAlbedo = vec3(0.0); vec3 proofHitWorld = vec3(0.0); uint proofHitFlags = 0u;");
            addition = replaceOnce(addition, "metallumGeometryTraceV1(geometryRay, rawHit, sourceAlbedo)",
                    "metallumGeometryTraceV1(geometryRay, rawHit, sourceAlbedo, proofHitWorld, proofHitFlags)");
            composition += "metallumImageEnergyV1(geometryRay, geometryCoefficient);\n"
                    + "metallumImageProofV1(geometryRay, firstHit, rawHit, proofHitWorld, proofHitFlags, geometryCoefficient);\n";
        }
        String diagnostic = switch (debugMode()) {
            case 1 -> "firstHit.a > 0.0 ? vec3(rawHit.yz, 0.0) : vec3(1.0,0.0,1.0)";
            case 2 -> "firstHit.a > 0.0 ? fract(vec3(rawHit.x) * vec3(0.1031,0.11369,0.13787)) : vec3(1.0,0.0,1.0)";
            case 3 -> "(rawHit.w == 1.0 || rawHit.w == 5.0 || rawHit.w == 6.0 || rawHit.w == 65.0 || rawHit.w == 129.0 || rawHit.w == 257.0) ? vec3(0.0,1.0,0.0) : (rawHit.w == 3.0 ? vec3(0.0,0.0,1.0) : vec3(1.0,0.0,1.0))";
            case 9 -> "(rawHit.w == -1.0) ? vec3(1.0,0.0,1.0)"
                    + " : (rawHit.w == -6.0) ? vec3(1.0,1.0,1.0)"
                    + " : (rawHit.w == -7.0) ? vec3(1.0,0.25,0.7)"
                    + " : (rawHit.w == -8.0) ? vec3(0.55,0.0,0.25)"
                    + " : (rawHit.w == 2.0) ? vec3(1.0,0.5,0.0)"
                    + " : (rawHit.w == -2.0) ? vec3(1.0,1.0,0.0)"
                    + " : (rawHit.w == -3.0) ? vec3(0.65,0.0,1.0)"
                    + " : (rawHit.w == -4.0) ? vec3(0.0,1.0,1.0)"
                    + " : (rawHit.w == -5.0) ? vec3(1.0,0.0,0.0)"
                    + " : (rawHit.w == 3.0) ? vec3(0.0,0.0,1.0)"
                    + " : ((rawHit.w == 1.0 || rawHit.w == 5.0 || rawHit.w == 6.0"
                    + " || rawHit.w == 65.0 || rawHit.w == 129.0 || rawHit.w == 257.0)"
                    + " ? vec3(0.0,1.0,0.0) : vec3(0.25,0.25,0.25))";
            case 4 -> "firstHit.a > 0.0 ? sourceAlbedo : vec3(1.0,0.0,1.0)";
            case 5 -> "firstHit.a > 0.0 ? firstHit.rgb : vec3(1.0,0.0,1.0)";
            case 6 -> "geometryCoefficient";
            case 7 -> "bodyRetention";
            case 8 -> "firstHit.a <= 0.0 ? vec3(1.0,0.0,1.0) : (rawHit.w == 257.0 ? vec3(1.0,0.55,0.0) : (rawHit.w == 65.0 ? vec3(1.0,0.0,0.0) : (rawHit.w == 129.0 ? vec3(1.0,1.0,0.0) : (rawHit.w == 6.0 ? vec3(0.0,0.0,1.0) : (rawHit.w == 5.0 ? vec3(0.0,1.0,1.0) : vec3(0.0,1.0,0.0)))))";
            default -> null;
        };
        if (diagnostic != null) composition += "if (geometryReceiver) displayDiagnostic = " + diagnostic + ";\n";
        int compose = environment.indexOf("vec3 result = reflectedEnvironment");
        if (compose < 0) throw new IllegalStateException("geometry body response anchor missing");
        environment = environment.substring(0,compose) + composition + environment.substring(compose);
        // Text blocks strip incidental indentation; insert by the stable token itself.
        int insertion = environment.indexOf("float environmentStyleWeight = ");
        if (insertion < 0) throw new IllegalStateException("geometry environment composition missing");
        environment = environment.substring(0, insertion) + addition + environment.substring(insertion);
        int main = source.indexOf("void main(");
        if (main < 0) throw new IllegalStateException("geometry main missing");
        // The ambient-only helper omits the legacy reflection sampler, but Geometry still uses its own capture.
        String mirrorSampler = pagedTerrain || source.contains("uniform sampler2D metallumPlanarReflection;")
                ? "" : "layout(binding = 11) uniform sampler2D metallumPlanarReflection;\n";
        String query = queryForDebugMode()
                .replace("METALLUM_GEOMETRY_PLANAR_BASE", usesPlanarBase ? "1" : "0");
        boolean celestialEnabled = source.contains("metallumEvaluateWaterCelestialReflectionV1(");
        environment = environment.replace("METALLUM_GEOMETRY_CELESTIAL_ENABLED", celestialEnabled ? "1" : "0");
        if (distantSsrEnabled()) {
            if (sharedWater && !reducedWaterPassEnabled()) {
                String traceSignature = "vec4 metallumGeometryTraceV1(MetallumGeometryRayV2 ray,";
                query = replaceOnce(query, traceSignature,
                        GeometryWaterDistantSsrShader.visibleHitHelper() + traceSignature);
                query = replaceOnce(query, "return found ? vec4(max(radiance, vec3(0.0)), 1.0) : vec4(0.0);", """
                        if (found && ray.waterReceiver > 0.5 && ray.waterSurfaceUp > 0.99) {
                            vec4 screenHit = metallumWaterVisibleGeometryHitV2(ray, nearest);
                            radiance = mix(radiance, screenHit.rgb, screenHit.a);
                        }
                        return found ? vec4(max(radiance, vec3(0.0)), 1.0) : vec4(0.0);
                        """.stripTrailing());
            }
            // Record only a positive prefix that the complete world query actually certified.
            query = replaceOnce(query, "return found ? vec4(max(radiance, vec3(0.0)), 1.0) : vec4(0.0);", """
                    if (!found && !unknownNearest && rawHit.w == 3.0) rawHit.y = nearest;
                    return found ? vec4(max(radiance, vec3(0.0)), 1.0) : vec4(0.0);""")
                    + GeometryWaterDistantSsrShader.helpers();
        }
        if (reducedWaterPassEnabled()) {
            // Reuse the existing scene declaration when present. Refraction owns its
            // independent color/depth samplers; this is only the Geometry query texture.
            if (!source.contains("uniform sampler2D metallumPlanarReflection;")) {
                mirrorSampler = "layout(binding = 11) uniform sampler2D metallumPlanarReflection;\n";
            }
            query = replaceOnce(query, "float waterRain; float waterReceiver;",
                    "vec2 waterReducedDepthSlope; float waterRain; float waterReceiver;");
            query = replaceOnce(query, "ray.receiverNormal = worldNormal;",
                    "ray.receiverNormal = worldNormal; ray.waterReducedDepthSlope = vec2(0.0);");
            query = replaceOnce(query, "ray.waterWarpStability =", """
                    #ifdef METALLUM_WATER_REDUCED_CAPTURE
                    normalFootprint *= 0.5;
                    #endif
                    ray.waterWarpStability =
                    """.stripTrailing());
            query = installReducedWaterCapture(query,
                    source.contains("uniform sampler2D metallumReflectionDepth;"))
                    + "\n" + GeometryWaterReducedShader.reconstruction();
        }
        return source.substring(0, main)
                + GeometryPuddleReflectionPolicy.shaderHelpers() + "\n"
                + mirrorSampler + query
                + "\n" + GeometryReflectionMaterialPolicy.shaderHelpers()
                + "\n" + environment + "\n" + source.substring(main);
    }

    /**
     * The status-reason view is a clone-only query variant; ordinary queries remain untouched.
     * Diagnostic rawHit.w codes: -1 disabled header, -6 ray starts in UNKNOWN coverage, 2 UNKNOWN
     * after a known coverage prefix, -7 intersected regional guard, -8 guard-transform/tree failure,
     * -2 DDA budget, -3 unknown source record, -5 invalid source escape,
     * 3 bounded miss/range.
     */
    private static String queryForDebugMode() {
        boolean ledger = GeometryReflectionTraceDiagnostic.ENABLED;
        if (debugMode() != 9 && !ledger)
            return finishQuery(QUERY, false, false);
        String query = QUERY;
        query = replaceOnce(query,
                "bool metallumGeometryRegionalUnknownV1(vec3 o, vec3 d, float limit, out float entry)",
                "bool metallumGeometryRegionalUnknownV1(vec3 o, vec3 d, float limit, out float entry, out float reason)");
        query = replaceOnce(query, "entry = limit;", "entry = limit; reason = 2.0;");
        query = replaceOnce(query,
                "entry = 0.0; return true; // A wrong backing transform cannot certify a hit.",
                "entry = 0.0; reason = -8.0; return true; // Diagnostic: guard transform mismatch.");
        query = replaceOnce(query,
                "entry=min(entry,hit);found=true;",
                "entry=min(entry,hit);found=true;reason=-7.0;");
        query = replaceOnce(query,
                "entry=0.0;return true; // An invalid guard escape cannot certify an interval.",
                "entry=0.0;reason=-8.0;return true; // Diagnostic: invalid guard escape.");
        query = replaceOnce(query, "float regionalEntry;", "float regionalEntry, regionalReason;");
        query = replaceOnce(query,
                "metallumGeometryRegionalUnknownV1(origin,direction,nearest,regionalEntry)",
                "metallumGeometryRegionalUnknownV1(origin,direction,nearest,regionalEntry,regionalReason)");
        query = replaceOnce(query,
                "nearest=min(nearest,regionalEntry);rawHit.w=2.0;",
                "nearest=min(nearest,regionalEntry);rawHit.w=regionalReason;");
        query = replaceOnce(query,
                "status = 2.0; return travelled;\n}",
                "status = -2.0; return travelled; // diagnostic-only DDA budget exhaustion\n}");
        query = replaceOnce(query,
                "if (metallumGeometry.words[0].w < 0.5) return vec4(0.0);",
                "if (metallumGeometry.words[0].w < 0.5) { rawHit.w = -1.0; return vec4(0.0); }");
        query = replaceOnce(query,
                "rawHit.w = coverageStatus;",
                "rawHit.w = coverageStatus;\n"
                        + "            if (coverageStatus == 2.0 && nearest <= 0.0) rawHit.w = -6.0;"
                        + " // diagnostic-only ray starts inside UNKNOWN coverage");
        query = replaceOnce(query,
                "sourceAlbedo = vec3(0.0); rawHit = vec4(-1.0,0.0,0.0,2.0);",
                "sourceAlbedo = vec3(0.0); rawHit = vec4(-1.0,0.0,0.0,-3.0);");
        query = replaceOnce(query,
                "rawHit = vec4(-1.0,0.0,0.0,2.0); // An invalid source escape leaves the closest hit unproven.",
                "rawHit = vec4(-1.0,0.0,0.0,-5.0); // Diagnostic: invalid source escape.");
        return finishQuery(query, ledger, true);
    }

    private static String finishQuery(String query, boolean ledger, boolean statusReasons) {
        if (ledger) query = imageLedgerQuery(query);
        if (GeometryReflectionRuntime.pagedTerrainEnabled()) {
            query = withPagedTerrain(query, ledger, statusReasons);
            if (Boolean.parseBoolean(System.getProperty("metallum.geometryReflection.cachedRootOrder", "true"))) {
                query = withCachedRootOrder(query);
            }
        }
        return withEntityTextureArray(query);
    }

    private static String withEntityTextureArray(String query) {
        return withEntityTextureArray(query, GeometryReflectionModelCapture.entityTextureArrayEnabled());
    }

    static String withEntityTextureArray(String query, boolean enabled) {
        if (!enabled) return query;
        String sampler = "layout(binding = 16) uniform sampler2DArray metallumEntityTextureArrayV1;";
        String arrayFlag = "if ((int(flags) & 512) != 0)";
        if (query.contains(sampler) && query.contains(arrayFlag)) return query;
        if (!query.contains(sampler)) {
            query = replaceOnce(query,
                    "layout(binding = 5) uniform sampler2D metallumChestAtlasV1;",
                    "layout(binding = 5) uniform sampler2D metallumChestAtlasV1;\n"
                            + "        " + sampler);
        }
        String chestSample = "    if ((int(flags) & 8) != 0)\n"
                + "        return metallumMaterialDecodeColor(textureGrad(metallumChestAtlasV1,uv,du,dv));";
        // Padded layers are one-mip nearest-repeat only. Sample the original texel, including
        // repeat at the upper edge, without reading any padding or changing same-shape filtering.
        String arrayBranch = "    " + arrayFlag + " {\n"
                + "        int layer = metallumGeometryEntityLayerV1(int(flags));\n"
                + "        if (logicalExtent.x > 0) {\n"
                + "            ivec2 texel = min(ivec2(fract(uv) * vec2(logicalExtent)), logicalExtent - 1);\n"
                + "            return metallumMaterialDecodeColor(texelFetch(metallumEntityTextureArrayV1,"
                + "ivec3(texel, layer), 0));\n"
                + "        }\n";
        String arraySample = arrayBranch
                + "        return metallumMaterialDecodeColor(textureGrad(metallumEntityTextureArrayV1,"
                + "vec3(uv, float(layer)),du,dv));\n"
                + "    }\n";
        String chestLod0 = "    if ((int(flags) & 8) != 0)\n"
                + "        return metallumMaterialDecodeColor(textureLod(metallumChestAtlasV1,uv,0.0));";
        String arrayLod0 = arrayBranch
                + "        return metallumMaterialDecodeColor(textureLod(metallumEntityTextureArrayV1,"
                + "vec3(uv, float(layer)),0.0));\n"
                + "    }\n";
        if (!query.contains(chestSample))
            throw new IllegalStateException("geometry entity texture-array sample anchor missing");
        // A shader bundle can contain repeated query bodies. Route each chest sample consistently.
        return query.replace(chestSample, arraySample + chestSample).replace(chestLod0, arrayLod0 + chestLod0);
    }

    /**
     * Replace the frame-wide BVH entry points while retaining the exact packed triangle,
     * material and lighting loop shared with the original renderer.
     */
    private static String withPagedTerrain(String query, boolean ledger, boolean statusReasons) {
        query = replaceOnce(query, """
                layout(std430, binding = 10) readonly buffer MetallumGeometryRegionalGuardsV1 {
                    vec4 words[];
                } metallumGeometryGuards;""", """
                layout(std430, binding = 10) readonly buffer MetallumGeometryTerrainPagesV1 {
                    vec4 words[];
                } metallumGeometryPages;""");
        query = replaceOnce(query, "vec3 origin; vec3 direction; vec3 receiverNormal;",
                "vec3 origin; vec3 direction; vec3 receiverNormal; vec3 cameraRelativeLaunch;");
        query = replaceRange(query, "ray.origin = vec3(metallumVoxelShadow.cameraBlockAndFlags.xyz",
                "ray.dxDirection = dFdx(ray.direction);", """
                ray.cameraRelativeLaunch = metallumVoxelShadow.cameraFractionAndMinTrans.xyz
                            + worldFromView * viewPosition + departureNormal * 0.025 + ray.direction * 0.015;
                    ray.origin = vec3(metallumVoxelShadow.cameraBlockAndFlags.xyz - ivec3(metallumGeometry.words[0].xyz))
                            + ray.cameraRelativeLaunch;
                    ray.dxOrigin = dFdx(ray.cameraRelativeLaunch);
                    ray.dyOrigin = dFdy(ray.cameraRelativeLaunch);
                    """);
        query = replaceRange(query, "vec4 metallumGeometrySourceWordV1(", "// Stop at the first unknown section", """
                vec4 metallumGeometryPageWordV1(int pageBase, int index, bool modelPacket) {
                    #if METALLUM_GEOMETRY_DYNAMIC_ENABLED
                    if (modelPacket) return metallumGeometryModels.words[index];
                    #endif
                    return metallumGeometryPages.words[pageBase + index];
                }
                bool metallumGeometryPageBeforeV1(ivec4 page, int triangle, ivec4 current, int currentTriangle) {
                    if (page.x != current.x) return page.x < current.x;
                    if (page.y != current.y) return page.y < current.y;
                    if (page.z != current.z) return page.z < current.z;
                    if (page.w != current.w) return page.w < current.w;
                    return triangle < currentTriangle;
                }
                float metallumGeometryPageTraceIdV1(ivec4 page, int triangle, bool modelPacket) {
                    if (modelPacket) return float(triangle + METALLUM_GEOMETRY_MODEL_HIT_BASE);
                    // Debug colors remain tied to a world section even when the directory slides.
                    uvec3 section = uvec3((ivec3(metallumGeometry.words[0].xyz) + page.xyz) / 16);
                    uint key = section.x * 0x9e3779b1u ^ section.y * 0x85ebca77u ^ section.z * 0xc2b2ae3du;
                    return float((key ^ uint(page.w) * 0x27d4eb2du ^ uint(triangle)) & 0xfffffu);
                }

                """);
        query = replaceRange(query, "float regionalEntry", "ivec3 axes = metallumGeometryRayAxesV1(direction);", """
                bool found = false;
                    bool winnerModel = false;
                    bool unknownNearest = coverageStatus != 3.0;
                    float uncertaintyLimit = unknownNearest ? nearest : 1.0e20;
                    ivec4 winningPage = ivec4(0);
                    int winningTriangle = 0;
                    """);
        query = replaceRange(query, "// The model packet uses", "// Packed BVH traversal", """
                // Certify the loaded ray prefix with DDA, then traverse actual page bounds.
                    // A page can extend into a neighboring cell, so a cell-only BVH walk can miss it.
                    for (int packet = 0; packet < 2; packet++) {
                        bool modelPacket = packet == 1;
                        if (modelPacket && !metallumGeometryDynamicReadyV1()) break;
                        vec3 overlayRadiance = vec3(0.0);
                        float overlayDistance = 1.0e20;
                        ivec4 overlayPage = ivec4(0);
                        int overlayTriangle = 0;
                        int directoryCount = modelPacket ? 1 : int(metallumGeometry.words[1].x);
                        int directoryNode = 0;
                        while (directoryNode < directoryCount) {
                            int pageBase = 0;
                            ivec4 pageKey = ivec4(0);
                            if (!modelPacket) {
                                int top = METALLUM_GEOMETRY_HEADER_VECTORS + directoryNode * 3;
                                vec4 lower = metallumGeometry.words[top];
                                vec4 upper = metallumGeometry.words[top + 1];
                                pageKey = ivec4(metallumGeometry.words[top + 2]);
                                int escape = int(lower.w);
                                if (escape <= directoryNode || escape > directoryCount) {
                                    rawHit = vec4(-1.0,0.0,0.0,METALLUM_PAGED_BAD_DIRECTORY);
                                    sourceAlbedo = vec3(0.0);
                                    return vec4(0.0);
                                }
                                if (!metallumGeometryBoxV1(origin, direction, lower.xyz, upper.xyz, nearest + 0.002)) {
                                    directoryNode = escape;
                                    continue;
                                }
                                if (pageKey.w == 0) {
                                    directoryNode++;
                                    continue;
                                }
                                if (pageKey.w == 3) {
                                    float entry;
                                    if (METALLUM_PAGED_CHECK_UNCERTAINTY && metallumGeometryIntervalV1(
                                            origin, direction, lower.xyz, upper.xyz, nearest + 0.002, entry)) {
                                        uncertaintyLimit = min(uncertaintyLimit, entry);
                                        if (overlayDistance >= uncertaintyLimit) overlayDistance = 1.0e20;
                                        if (entry <= nearest) {
                                            nearest = entry;
                                            found = false;
                                            unknownNearest = true;
                                            sourceAlbedo = vec3(0.0);
                                            rawHit = vec4(METALLUM_PAGED_UNKNOWN_KEY,METALLUM_PAGED_UNKNOWN_BOUNDS);
                                            if (nearest <= 0.0) return vec4(0.0);
                                        }
                                    }
                                    directoryNode = escape;
                                    continue;
                                }
                                pageBase = int(upper.w);
                                if ((pageKey.w != 1 && pageKey.w != 2) || pageBase < 0) {
                                    rawHit = vec4(-1.0,0.0,0.0,METALLUM_PAGED_BAD_DIRECTORY);
                                    sourceAlbedo = vec3(0.0);
                                    return vec4(0.0);
                                }
                                directoryNode = escape;
                            } else {
                                directoryNode++;
                            }
                            // Compute the same section-local ray regardless of directory origin.
                            ivec3 pageWorld = ivec3(metallumGeometry.words[0].xyz) + pageKey.xyz;
                            vec3 localOrigin = modelPacket ? origin
                                    : vec3(metallumVoxelShadow.cameraBlockAndFlags.xyz - pageWorld)
                                            + ray.cameraRelativeLaunch;
                            vec4 metadata = metallumGeometryPageWordV1(pageBase, 1, modelPacket);
                            int nodeCount = int(metadata.x), triBase = int(metadata.y);
                            int node = 0;
                            int enabledArrayLayers = modelPacket ? int(metallumGeometryPageWordV1(0, 2, true).x) : 0;
                            """);
        query = replaceRange(query, "// The immutable guard header", "if ((sourceFlags & 32) != 0)", "");
        int begin = query.indexOf("// Packed BVH traversal");
        int end = query.indexOf("bool hitInPacket", begin);
        if (begin < 0 || end < 0) throw new IllegalStateException("paged local BVH loop missing");
        String visit = query.substring(begin, end)
                .replace("metallumGeometrySourceWordV1(", "metallumGeometryPageWordV1(pageBase, ")
                .replace("metallumGeometryBoxV1(origin, direction", "metallumGeometryBoxV1(localOrigin, direction")
                .replace("metallumGeometryTriangleV1(origin,axes", "metallumGeometryTriangleV1(localOrigin,axes")
                .replace("metallumGeometryIntervalV1(origin,direction", "metallumGeometryIntervalV1(localOrigin,direction");
        visit = replaceOnce(visit, "nearest = min(nearest,entry); found = false; unknownNearest = true;",
                "nearest = min(nearest,entry); uncertaintyLimit = min(uncertaintyLimit,entry); "
                        + "found = false; unknownNearest = true; "
                        + "if (overlayDistance >= uncertaintyLimit) overlayDistance = 1.0e20;");
        visit = replaceRange(visit, "if (unknownNearest && distance >= nearest) continue;", "vec3 e1 =", """
                if (distance >= uncertaintyLimit || (unknownNearest && distance >= nearest)) continue;
                    bool overlay = (sourceFlags & 1) != 0;
                    int triangle = int(p2.w);
                    // Terrain wins a coplanar model tie. A stable page/triangle key resolves terrain ties.
                    bool winsTie = !modelPacket && metallumGeometryPageBeforeV1(
                            pageKey, triangle, winningPage, winningTriangle);
                    if (!overlay && (distance > nearest || (found && distance == nearest && !winsTie))) continue;
                    """);
        visit = replaceOnce(visit,
                "if (distance < overlayDistance) { overlayDistance = distance; overlayRadiance = albedo * p1.w * texel.a; }",
                """
                if (distance < overlayDistance || (distance == overlayDistance && !modelPacket
                            && metallumGeometryPageBeforeV1(pageKey, triangle, overlayPage, overlayTriangle))) {
                        overlayDistance = distance;
                        overlayRadiance = albedo * p1.w * texel.a;
                        overlayPage = pageKey;
                        overlayTriangle = triangle;
                    }""");
        visit = replaceRange(visit, "float hitId = p2.w", "rawHit = vec4(hitId", """
                winnerModel = modelPacket;
                    winningPage = pageKey;
                    winningTriangle = triangle;
                    float hitId = metallumGeometryPageTraceIdV1(pageKey, triangle, modelPacket);
                    """);
        query = query.substring(0, begin) + visit + query.substring(end);
        query = replaceRange(query, "bool hitInPacket =", "return found ? vec4(max(radiance, vec3(0.0)), 1.0) : vec4(0.0);", """
                }
                        if (found && winnerModel == modelPacket && abs(overlayDistance - nearest) < 0.002) {
                            radiance += overlayRadiance;
                        }
                    }
                    """);
        if (GeometryReflectionRuntime.cellLookupEnabled()) query = withPagedCellLookup(query, statusReasons);
        return query
                .replace("METALLUM_GEOMETRY_DYNAMIC_ENABLED", GeometryReflectionDynamicModels.active() ? "1" : "0")
                .replace("METALLUM_GEOMETRY_MODEL_HIT_BASE", Integer.toString(GeometryReflectionBvh.MAX_TRIANGLES))
                .replace("METALLUM_GEOMETRY_HEADER_VECTORS", Integer.toString(GeometryReflectionBvh.HEADER_VECTORS))
                .replace("METALLUM_PAGED_CHECK_UNCERTAINTY", ledger ? "!skipRegionalGuard" : "true")
                .replace("METALLUM_PAGED_UNKNOWN_KEY", ledger
                        ? "(metallumGeometry.words[0].xyz + vec3(pageKey.xyz)) / 16.0"
                        : "-1.0,0.0,0.0")
                .replace("METALLUM_PAGED_UNKNOWN_BOUNDS", statusReasons ? "-7.0" : "2.0")
                .replace("METALLUM_PAGED_BAD_DIRECTORY", statusReasons ? "-5.0" : "2.0");
    }

    private static String withPagedCellLookup(String query, boolean statusReasons) {
        query = replaceOnce(query, "// Stop at the first unknown section", """
                const ivec3 METALLUM_CELL_GRID_V1 = ivec3(METALLUM_CELL_GRID_XZ, METALLUM_CELL_GRID_Y,
                                                        METALLUM_CELL_GRID_XZ);
                const int METALLUM_CELL_GRID_COUNT_V1 = METALLUM_CELL_GRID_V1.x * METALLUM_CELL_GRID_V1.y
                        * METALLUM_CELL_GRID_V1.z;
                const int METALLUM_CELL_MAX_REFERENCES_V1 = METALLUM_CELL_GRID_COUNT_V1 * 81;
                const int METALLUM_CELL_MAX_VISITS_V1 = METALLUM_CELL_GRID_V1.x + METALLUM_CELL_GRID_V1.y
                        + METALLUM_CELL_GRID_V1.z - 2;

                struct MetallumGeometryCellCursorV1 {
                    ivec3 cell;
                    ivec3 stepCell;
                    vec3 nextEdge;
                    float entered;
                    int previousCell;
                    int nextReference;
                    int endReference;
                    int visitedCells;
                };

                MetallumGeometryCellCursorV1 metallumGeometryStartCellsV1(vec3 o, vec3 d) {
                    MetallumGeometryCellCursorV1 cursor;
                    cursor.cell = ivec3(floor(o / 16.0));
                    cursor.stepCell = ivec3(sign(d));
                    cursor.nextEdge = vec3(METALLUM_CELL_MAX_DISTANCE + 1.0);
                    cursor.entered = 0.0;
                    cursor.previousCell = -1;
                    cursor.nextReference = -1;
                    cursor.endReference = 0;
                    cursor.visitedCells = 0;
                    for (int axis = 0; axis < 3; axis++) {
                        if (cursor.stepCell[axis] < 0 && o[axis] == float(cursor.cell[axis]) * 16.0)
                            cursor.cell[axis]--;
                        if (cursor.stepCell[axis] != 0) {
                            cursor.nextEdge[axis] = (float(cursor.cell[axis] + max(cursor.stepCell[axis], 0))
                                    * 16.0 - o[axis]) / d[axis];
                        }
                    }
                    return cursor;
                }

                ivec3 metallumGeometryFringeCoordinatesV1(int index) {
                    int row = index / METALLUM_CELL_GRID_V1.x;
                    return ivec3(index % METALLUM_CELL_GRID_V1.x, row % METALLUM_CELL_GRID_V1.y,
                                 row / METALLUM_CELL_GRID_V1.y);
                }

                int metallumGeometryFringeIndexV1(ivec3 cell) {
                    ivec3 fringe = cell + ivec3(1);
                    if (any(lessThan(fringe, ivec3(0))) || any(greaterThanEqual(fringe, METALLUM_CELL_GRID_V1)))
                        return -1;
                    return fringe.x + METALLUM_CELL_GRID_V1.x * (fringe.y + METALLUM_CELL_GRID_V1.y * fringe.z);
                }

                float metallumGeometryNextCellEdgeV1(MetallumGeometryCellCursorV1 cursor) {
                    return min(cursor.nextEdge.x, min(cursor.nextEdge.y, cursor.nextEdge.z));
                }

                void metallumGeometryAdvanceCellV1(inout MetallumGeometryCellCursorV1 cursor, vec3 o, vec3 d,
                        float edge) {
                    bvec3 crossed = equal(cursor.nextEdge, vec3(edge));
                    for (int axis = 0; axis < 3; axis++) if (crossed[axis]) {
                        cursor.cell[axis] += cursor.stepCell[axis];
                        cursor.nextEdge[axis] = (float(cursor.cell[axis] + max(cursor.stepCell[axis], 0))
                                * 16.0 - o[axis]) / d[axis];
                    }
                    cursor.entered = max(edge, 0.0);
                }

                float metallumGeometryCellCoverageV1(vec3 o, vec3 d, int gridBase, out float status) {
                    MetallumGeometryCellCursorV1 cursor = metallumGeometryStartCellsV1(o, d);
                    status = 3.0;
                    for (int i = 0; i <= METALLUM_CELL_MAX_VISITS_V1; i++) {
                        int cellIndex = metallumGeometryFringeIndexV1(cursor.cell);
                        if (cellIndex < 0) return cursor.entered;
                        if (metallumGeometry.words[gridBase + cellIndex].z < 0.5) {
                            status = 2.0;
                            return cursor.entered;
                        }
                        float edge = metallumGeometryNextCellEdgeV1(cursor);
                        if (edge > METALLUM_CELL_MAX_DISTANCE) return METALLUM_CELL_MAX_DISTANCE;
                        metallumGeometryAdvanceCellV1(cursor, o, d, edge);
                    }
                    status = METALLUM_CELL_DDA_BUDGET;
                    return cursor.entered;
                }

                int metallumGeometryNextCellLeafV1(inout MetallumGeometryCellCursorV1 cursor, vec3 o, vec3 d,
                        float limit, ivec2 storage, int nodeCount) {
                    while (cursor.entered <= limit) {
                        int cellIndex = metallumGeometryFringeIndexV1(cursor.cell);
                        if (cellIndex < 0) return -1;
                        if (cursor.nextReference < 0) {
                            cursor.visitedCells++;
                            if (cursor.visitedCells > METALLUM_CELL_MAX_VISITS_V1) return -2;
                            ivec2 span = ivec2(metallumGeometry.words[storage.x + cellIndex].xy);
                            if (span.x < 0 || span.y < 0 || span.x > METALLUM_CELL_MAX_REFERENCES_V1 - span.y)
                                return -2;
                            cursor.nextReference = span.x;
                            cursor.endReference = span.x + span.y;
                        }
                        while (cursor.nextReference < cursor.endReference) {
                            int reference = cursor.nextReference++;
                            vec4 pair = metallumGeometry.words[storage.y + reference / 2];
                            ivec2 record = ivec2((reference & 1) == 0 ? pair.xy : pair.zw);
                            int lo = record.y & 2047, hi = record.y >> 11;
                            if (record.x < 0 || record.x >= nodeCount || hi >= METALLUM_CELL_GRID_COUNT_V1
                                    || hi < lo) return -2;
                            // A rectangular reference span intersects consecutive DDA cells only.
                            // The preceding cell determines whether the entire leaf was already queried.
                            if (cursor.previousCell >= lo && cursor.previousCell <= hi) {
                                ivec3 prior = metallumGeometryFringeCoordinatesV1(cursor.previousCell);
                                if (all(greaterThanEqual(prior, metallumGeometryFringeCoordinatesV1(lo)))
                                        && all(lessThanEqual(prior, metallumGeometryFringeCoordinatesV1(hi))))
                                    continue;
                            }
                            return record.x;
                        }
                        cursor.previousCell = cellIndex;
                        float edge = metallumGeometryNextCellEdgeV1(cursor);
                        if (edge > limit) return -1;
                        metallumGeometryAdvanceCellV1(cursor, o, d, edge);
                        cursor.nextReference = -1;
                    }
                    return -1;
                }
                // Stop at the first unknown section""");
        query = replaceOnce(query, "float nearest = metallumGeometryCoverageV1(origin, direction, coverageStatus);", """
                ivec2 cellsStorage = ivec2(metallumGeometry.words[1].yz);
                bool gridPublished = cellsStorage.x != 0;
                int publishedNodes = int(metallumGeometry.words[1].x);
                if (gridPublished && (cellsStorage.x != METALLUM_GEOMETRY_HEADER_VECTORS + 3 * publishedNodes
                        || cellsStorage.y != cellsStorage.x + METALLUM_CELL_GRID_COUNT_V1)) {
                    rawHit = vec4(-1.0,0.0,0.0,METALLUM_PAGED_BAD_DIRECTORY);
                    sourceAlbedo = vec3(0.0);
                    return vec4(0.0);
                }
                float nearest = gridPublished
                        ? metallumGeometryCellCoverageV1(origin, direction, cellsStorage.x, coverageStatus)
                        : metallumGeometryCoverageV1(origin, direction, coverageStatus);""");
        query = replaceOnce(query, "while (directoryNode < directoryCount) {", """
                bool useCells = gridPublished && !modelPacket;
                MetallumGeometryCellCursorV1 cellCursor;
                if (useCells) cellCursor = metallumGeometryStartCellsV1(origin, direction);
                while (useCells || directoryNode < directoryCount) {
                    if (useCells) {
                        directoryNode = metallumGeometryNextCellLeafV1(cellCursor, origin, direction,
                                nearest + 0.002, cellsStorage, directoryCount);
                        if (directoryNode == -1) break;
                        if (directoryNode < 0) {
                            rawHit = vec4(-1.0,0.0,0.0,METALLUM_PAGED_BAD_DIRECTORY);
                            sourceAlbedo = vec3(0.0);
                            return vec4(0.0);
                        }
                    }
                """);
        query = replaceOnce(query, "if (escape <= directoryNode || escape > directoryCount)", """
                if (escape <= directoryNode || escape > directoryCount
                        || (useCells && (escape != directoryNode + 1 || pageKey.w == 0)))""");
        return query
                .replace("METALLUM_CELL_GRID_XZ", Integer.toString(GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS + 2))
                .replace("METALLUM_CELL_GRID_Y", Integer.toString(GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS + 2))
                .replace("METALLUM_CELL_DDA_BUDGET", statusReasons ? "-2.0" : "2.0")
                .replace("METALLUM_CELL_MAX_DISTANCE", Float.toString(GeometryReflectionRangeConfig.MAX_DISTANCE_BLOCKS));
    }

    private static int blockEnd(String source, int brace) {
        if (brace < 0) throw new IllegalStateException("geometry shader block is missing");
        int depth = 1;
        for (int i = brace + 1; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return i + 1;
        }
        throw new IllegalStateException("geometry shader block is unbalanced");
    }

    private static String replaceRange(String source, String from, String to, String replacement) {
        int start = source.indexOf(from);
        int end = start < 0 ? -1 : source.indexOf(to, start + from.length());
        if (end < 0) throw new IllegalStateException("geometry query range missing: " + from);
        return source.substring(0, start) + replacement + source.substring(end);
    }

    private static String imageLedgerQuery(String query) {
        query = replaceOnce(query, "// Called once unconditionally for all lanes, before receiver admission.",
                GeometryReflectionTraceDiagnostic.shaderHelpers()
                        + "\n// Called once unconditionally for all lanes, before receiver admission.");
        query = replaceOnce(query,
                "vec4 metallumGeometryTraceV1(MetallumGeometryRayV2 ray, out vec4 rawHit, out vec3 sourceAlbedo)",
                "vec4 metallumGeometryTraceLedgerInnerV1(MetallumGeometryRayV2 ray, out vec4 rawHit, "
                        + "out vec3 sourceAlbedo, out vec2 rejected, out vec3 hitWorld, out uint hitFlags, bool skipRegionalGuard)");
        query = replaceOnce(query, "sourceAlbedo = vec3(0.0);\n    rawHit",
                "sourceAlbedo = vec3(0.0); rejected = vec2(0.0); hitWorld = vec3(0.0); hitFlags = 0u;\n    rawHit");
        query = replaceOnce(query, "distance > nearest + 0.002) continue;",
                "distance > nearest + 0.002) { rejected.y = 1.0; continue; }");
        query = replaceOnce(query, "if (texel.a < p0.w) continue;",
                "if (texel.a < p0.w) { rejected.x = 1.0; continue; }");
        query = replaceOnce(query, "nearest = distance; found = true; unknownNearest = false; sourceAlbedo = albedo;",
                "nearest = distance; found = true; unknownNearest = false; sourceAlbedo = albedo; "
                        + "hitWorld = origin + direction * distance + metallumGeometry.words[0].xyz; hitFlags = uint(sourceFlags);");
        query = replaceOnce(query,
                "bool regionalUnknown = metallumGeometryRegionalUnknownV1(origin,direction,nearest,regionalEntry,regionalReason);",
                "bool regionalUnknown = skipRegionalGuard ? false : metallumGeometryRegionalUnknownV1(origin,direction,nearest,regionalEntry,regionalReason);");
        return query + """
                vec4 metallumGeometryTraceV1(MetallumGeometryRayV2 ray, out vec4 rawHit, out vec3 sourceAlbedo,
                        out vec3 hitWorld, out uint hitFlags) {
                    vec2 rejected;
                    vec4 hit = metallumGeometryTraceLedgerInnerV1(ray, rawHit, sourceAlbedo, rejected, hitWorld, hitFlags, false);
                    if (metallumImageMirrorV1(ray)) {
                        metallumImageCountV1(4);
                        if (rejected.x > 0.0) metallumImageCountV1(17);
                        if (rejected.y > 0.0) metallumImageCountV1(18);
                        if (hit.a > 0.0) {
                            metallumImageCountV1(5);
                            uint energy = uint(clamp(max(hit.r, max(hit.g, hit.b)), 0.0, 10.0) * 4096.0);
                            atomicAdd(metallumImageLedger.words[4 + 19], energy);
                            if (hitWorld.x >= 243.99 && hitWorld.x <= 246.01
                                    && hitWorld.y >= 65.99 && hitWorld.y <= 71.01
                                    && hitWorld.z >= 147.99 && hitWorld.z <= 150.01) {
                                metallumImageCountV1(6);
                                atomicAdd(metallumImageLedger.words[4 + 22], energy);
                            }
                        } else {
                            int reason = rawHit.w == 3.0 ? 7 : rawHit.w == -6.0 ? 8
                                    : rawHit.w == 2.0 ? 9 : rawHit.w == -7.0 ? 10
                                    : rawHit.w == -8.0 ? 11 : rawHit.w == -3.0 ? 12
                                    : rawHit.w == -4.0 ? 13 : rawHit.w == -2.0 ? 14
                                    : rawHit.w == -5.0 ? 15 : 16;
                            metallumImageCountV1(reason);
                            // Explicit counterfactual sample, never substituted into the image.
                            if (reason == 10 && (int(gl_FragCoord.x) & 15) == 0 && (int(gl_FragCoord.y) & 15) == 0) {
                                vec4 oracleRaw; vec3 oracleAlbedo, oracleWorld; vec2 oracleRejected; uint oracleFlags;
                                vec4 oracle = metallumGeometryTraceLedgerInnerV1(ray, oracleRaw, oracleAlbedo,
                                        oracleRejected, oracleWorld, oracleFlags, true);
                                metallumImageCountV1(24);
                                if (oracle.a > 0.0) {
                                    metallumImageCountV1(25);
                                    if (oracleWorld.x >= 243.99 && oracleWorld.x <= 246.01
                                            && oracleWorld.y >= 65.99 && oracleWorld.y <= 71.01
                                            && oracleWorld.z >= 147.99 && oracleWorld.z <= 150.01) metallumImageCountV1(26);
                                } else if (oracleRaw.w != 3.0) metallumImageCountV1(27);
                            }
                        }
                    }
                    return hit;
                }
                """;
    }

    private static final int CACHED_ROOT_PAGE_MARKER = 21153;
    private static String withCachedRootOrder(String query) {
        query = replaceOnce(query, "bool metallumGeometryBoxV1(", """
                bool metallumGeometryRootBoxEntryV1(vec3 o, vec3 d, vec3 lo, vec3 hi,
                        float limit, out float entry) {
                    // Identical expansion and slab arithmetic to metallumGeometryBoxV1.
                    vec3 margin = max(abs(lo), abs(hi)) * 2.5e-7 + vec3(1.0e-6);
                    return metallumGeometryIntervalV1(o,d,lo-margin,hi+margin,limit,entry);
                }
                bool metallumGeometryBoxV1(""");
        int start = query.indexOf("// Packed BVH traversal advances at least one node per iteration.");
        int stop = query.indexOf("if (found && winnerModel == modelPacket", start);
        if (start < 0 || stop < start) throw new IllegalStateException("Cached root traversal source anchors changed");
        String visit = query.substring(start, stop);
        visit = replaceOnce(visit, "for (int visits = 0; visits < nodeCount && node < nodeCount; visits++) {", """
                int spanCount = 1, rightRoot = 0;
                bool cachedRoots = false, rightFirst = false;
                bool leftPass = false, rightPass = false, leftLeaf = false, rightLeaf = false;
                float leftEntry = 0.0, rightEntry = 0.0;
                if (!modelPacket && pageKey.w == 1 && int(metadata.w) == CACHED_ROOT_PAGE_MARK && nodeCount > 2) {
                    vec4 rootLo = metallumGeometryPageWordV1(pageBase, CACHED_ROOT_HEADER, false);
                    vec4 rootHi = metallumGeometryPageWordV1(pageBase, CACHED_ROOT_HEADER + 1, false);
                    if (int(rootLo.w) == nodeCount && rootHi.w < 0.0) {
                        float entryLimit = nearest + 0.002;
                        if (!metallumGeometryBoxV1(localOrigin, direction, rootLo.xyz, rootHi.xyz, entryLimit)) {
                            spanCount = 0; // Identical root rejection; its verified escape is nodeCount.
                        } else {
                            vec4 leftLo = metallumGeometryPageWordV1(pageBase, CACHED_ROOT_HEADER + 3, false);
                            rightRoot = int(leftLo.w);
                            if (rightRoot > 1 && rightRoot < nodeCount) {
                                vec4 leftHi = metallumGeometryPageWordV1(pageBase, CACHED_ROOT_HEADER + 4, false);
                                int rightBase = CACHED_ROOT_HEADER + 3 * rightRoot;
                                vec4 rightLo = metallumGeometryPageWordV1(pageBase, rightBase, false);
                                vec4 rightHi = metallumGeometryPageWordV1(pageBase, rightBase + 1, false);
                                leftLeaf = leftHi.w >= 0.0;
                                rightLeaf = rightHi.w >= 0.0;
                                bool leftSpanFits = leftLeaf ? rightRoot == 2 : rightRoot >= 4;
                                bool rightSpanFits = rightLeaf ? rightRoot + 1 == nodeCount : rightRoot + 3 <= nodeCount;
                                if (int(rightLo.w) == nodeCount && leftSpanFits && rightSpanFits) {
                                    cachedRoots = true;
                                    spanCount = 2;
                                    leftPass = metallumGeometryRootBoxEntryV1(localOrigin, direction,
                                            leftLo.xyz, leftHi.xyz, entryLimit, leftEntry);
                                    rightPass = metallumGeometryRootBoxEntryV1(localOrigin, direction,
                                            rightLo.xyz, rightHi.xyz, entryLimit, rightEntry);
                                    rightFirst = leftPass && rightPass && rightEntry < leftEntry;
                                }
                            }
                        }
                    }
                }
                for (int span = 0; span < spanCount; span++) {
                    node = 0;
                    int endNode = nodeCount, cachedLeaf = -1;
                    if (cachedRoots) {
                        bool right = (span == 0) == rightFirst;
                        bool initialPass = right ? rightPass : leftPass;
                        float cachedEntry = right ? rightEntry : leftEntry;
                        // A smaller limit changes only the far endpoint, not ray entry.
                        if (!initialPass || !(nearest + 0.002 >= cachedEntry)) continue;
                        int child = right ? rightRoot : 1;
                        bool leafRoot = right ? rightLeaf : leftLeaf;
                        node = leafRoot ? child : child + 1;
                        cachedLeaf = leafRoot ? child : -1;
                        endNode = right ? nodeCount : rightRoot;
                    }
                    for (int visits = 0; visits < nodeCount && node < endNode; visits++) {
                """.replace("CACHED_ROOT_PAGE_MARK", Integer.toString(CACHED_ROOT_PAGE_MARKER))
                        .replace("CACHED_ROOT_HEADER", Integer.toString(GeometryReflectionBvh.HEADER_VECTORS)));
        visit = replaceOnce(visit, "if (!metallumGeometryBoxV1(localOrigin, direction, lo.xyz, hi.xyz, nearest + 0.002)) {",
                "if (node != cachedLeaf && !metallumGeometryBoxV1(localOrigin, direction, lo.xyz, hi.xyz, nearest + 0.002)) {");
        visit = replaceOnce(visit, "escape > nodeCount", "escape > endNode");
        visit = replaceOnce(visit, "if (node < nodeCount) {", "if (node < endNode) {");
        int close = visit.lastIndexOf('}');
        if (close < 0) throw new IllegalStateException("Cached subtree completion anchor changed");
        visit = visit.substring(0, close) + "}\n" + visit.substring(close);
        return query.substring(0, start) + visit + query.substring(stop);
    }

    private static String replaceOnce(String source, String from, String to) {
        int at = source.indexOf(from);
        if (at < 0 || source.indexOf(from, at + from.length()) >= 0) {
            throw new IllegalStateException("geometry reason diagnostic anchor missing or repeated: " + from);
        }
        return source.substring(0, at) + to + source.substring(at + from.length());
    }
}
