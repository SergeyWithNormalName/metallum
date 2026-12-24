package com.metallum.client.lighting.reflection.geometry;

/** Guided reconstruction for the optional reduced Geometry-water query. */
public final class GeometryWaterReducedShader {
    private GeometryWaterReducedShader() { }

    /**
     * GLSL helper inserted into the full-resolution water fragment shader.
     * Binding 11 is the existing native-overridden planar texture in paged Geometry.
     */
    public static String reconstruction() {
        String shader = """
                // The producer reserves the all-zero payload for rawHit.w == 3 only.
                // R remains the receiver depth, so clear/unknown texels (R == -1) never certify sky.
                bool metallumWaterReducedDecodeV1(ivec2 pixel, MetallumGeometryRayV2 ray,
                        out float receiverDepth, out vec3 radiance, out float hitDistance,
                        out uint faceClass, out bool certifiedSkyMiss) {
                    vec4 sampleData = texelFetch(metallumPlanarReflection, pixel, 0);
                    receiverDepth = sampleData.r;
                    radiance = vec3(0.0);
                    hitDistance = 0.0;
                    faceClass = 0u;
                    certifiedSkyMiss = false;

                    if (!(receiverDepth > 0.0 && receiverDepth <= 1.0)
                            || !(sampleData.g >= 0.0 && sampleData.g <= 16777215.0)
                            || !(sampleData.b >= 0.0 && sampleData.b <= 16777215.0)
                            || !(sampleData.a >= 0.0 && sampleData.a <= 6.0)) return false;

                    vec2 reducedSize = vec2(textureSize(metallumPlanarReflection, 0));
                    vec2 fullSize = max(vec2(metallumLighting.extentAndClusterCap.xy), vec2(1.0));
                    vec2 reducedToFull = fullSize / reducedSize;
                    vec2 reducedCoord = (vec2(pixel) + vec2(0.5)) * reducedToFull;
                    vec2 sourceOffset = reducedCoord - gl_FragCoord.xy;
                    float expectedDepth = gl_FragCoord.z + dot(ray.waterReducedDepthSlope, sourceOffset);
                    float depthTolerance = max(2.0e-5,
                            0.35 * (abs(ray.waterReducedDepthSlope.x) + abs(ray.waterReducedDepthSlope.y)));
                    if (abs(receiverDepth - expectedDepth) > depthTolerance) return false;

                    uint packedRg = uint(sampleData.g);
                    uint packedBd = uint(sampleData.b);
                    faceClass = uint(sampleData.a);
                    // Producer writes these three zeros only for the certified sky-miss status.
                    if (packedRg == 0u && packedBd == 0u && faceClass == 0u) {
                        certifiedSkyMiss = true;
                        return true;
                    }
                    if (faceClass < 1u || faceClass > 6u) return false;

                    uint rQ = packedRg & 4095u;
                    uint gQ = (packedRg >> 12u) & 4095u;
                    uint bQ = packedBd & 4095u;
                    uint distanceQ = (packedBd >> 12u) & 4095u;
                    // 4095 is reserved: the producer caps radiance at 4094 to keep the
                    // inverse mapping finite, and zero distance is reserved for sky.
                    if (rQ >= 4095u || gQ >= 4095u || bQ >= 4095u || distanceQ == 0u) return false;
                    radiance = vec3(float(rQ) / float(4095u - rQ),
                            float(gQ) / float(4095u - gQ), float(bQ) / float(4095u - bQ));
                    bool ssrHit = faceClass >= 7u;
                    hitDistance = float(distanceQ) * (ssrHit ? (1.0 / 8.0) : (1.0 / 32.0));
                    return true;
                }

                vec3 metallumWaterReducedFaceNormalV1(uint faceClass) {
                    if (faceClass == 1u) return vec3(1.0, 0.0, 0.0);
                    if (faceClass == 2u) return vec3(-1.0, 0.0, 0.0);
                    if (faceClass == 3u) return vec3(0.0, 1.0, 0.0);
                    if (faceClass == 4u) return vec3(0.0, -1.0, 0.0);
                    if (faceClass == 5u) return vec3(0.0, 0.0, 1.0);
                    return vec3(0.0, 0.0, -1.0);
                }

                vec2 metallumWaterReducedTexelOffsetV1(ivec2 pixel, vec2 fullSize, vec2 reducedSize) {
                    vec2 fullPixelCenter = (vec2(pixel) + vec2(0.5)) * (fullSize / reducedSize);
                    return fullPixelCenter - gl_FragCoord.xy;
                }

                bool metallumSampleReducedWaterV1(MetallumGeometryRayV2 ray, out vec4 reflection) {
                    reflection = vec4(0.0);
                    if (ray.waterReceiver < 0.5 || ray.waterSurfaceUp < 0.90
                            || ray.waterWarpStability < 0.45) return false;

                    ivec2 reducedSizeI = textureSize(metallumPlanarReflection, 0);
                    ivec2 fullSizeI = ivec2(metallumLighting.extentAndClusterCap.xy);
                    if (any(lessThanEqual(reducedSizeI, ivec2(1)))
                            || any(lessThanEqual(fullSizeI, ivec2(1)))) return false;
                    vec2 reducedSize = vec2(reducedSizeI);
                    vec2 fullSize = vec2(fullSizeI);
                    vec2 scale = reducedSize / fullSize;
                    // This helper is specifically for a half-resolution receiver query.
                    if (any(lessThan(scale, vec2(0.45))) || any(greaterThan(scale, vec2(0.55)))) return false;

                    // gl_FragCoord and texelFetch use the same transformed raster convention.
                    vec2 reducedPixel = gl_FragCoord.xy * scale - vec2(0.5);
                    ivec2 base = ivec2(floor(reducedPixel));
                    ivec2 last = reducedSizeI - ivec2(1);
                    if (any(lessThan(base, ivec2(0))) || any(greaterThanEqual(base + ivec2(1), last + ivec2(1))))
                        return false;
                    vec2 blend = fract(reducedPixel);
                    ivec2 p00 = base;
                    ivec2 p10 = base + ivec2(1, 0);
                    ivec2 p01 = base + ivec2(0, 1);
                    ivec2 p11 = base + ivec2(1, 1);

                    float depth00, depth10, depth01, depth11;
                    float distance00, distance10, distance01, distance11;
                    vec3 color00, color10, color01, color11;
                    uint face00, face10, face01, face11;
                    bool sky00, sky10, sky01, sky11;
                    if (!metallumWaterReducedDecodeV1(p00, ray, depth00, color00, distance00, face00, sky00)
                            || !metallumWaterReducedDecodeV1(p10, ray, depth10, color10, distance10, face10, sky10)
                            || !metallumWaterReducedDecodeV1(p01, ray, depth01, color01, distance01, face01, sky01)
                            || !metallumWaterReducedDecodeV1(p11, ray, depth11, color11, distance11, face11, sky11))
                        return false;

                    bool allSky = sky00 && sky10 && sky01 && sky11;
                    bool allHits = !sky00 && !sky10 && !sky01 && !sky11;
                    if (allSky) return true;
                    if (!allHits || face00 != face10 || face00 != face01 || face00 != face11) return false;

                    // A face class plus its depth along the locally differentiated rays is
                    // the available identity proxy. Reproject all four hits to one flat plane;
                    // non-planar, edge, and unsupported hits fall back to the full-resolution query.
                    vec3 faceNormal = metallumWaterReducedFaceNormalV1(face00);
                    float faceDenominator = dot(faceNormal, ray.direction);
                    if (abs(faceDenominator) < 0.15) return false;
                    float distanceSpread = length(ray.dxOrigin) + length(ray.dyOrigin)
                            + 128.0 * (length(ray.dxDirection) + length(ray.dyDirection));
                    float planeTolerance = 0.045 + min(0.22, 2.0 * distanceSpread);
                    vec2 offsets[4];
                    offsets[0] = metallumWaterReducedTexelOffsetV1(p00, fullSize, reducedSize);
                    offsets[1] = metallumWaterReducedTexelOffsetV1(p10, fullSize, reducedSize);
                    offsets[2] = metallumWaterReducedTexelOffsetV1(p01, fullSize, reducedSize);
                    offsets[3] = metallumWaterReducedTexelOffsetV1(p11, fullSize, reducedSize);
                    float distances[4];
                    distances[0] = distance00; distances[1] = distance10;
                    distances[2] = distance01; distances[3] = distance11;
                    float planeOffset = 0.0;
                    for (int i = 0; i < 4; i++) {
                        vec3 sampleOrigin = ray.origin + ray.dxOrigin * offsets[i].x + ray.dyOrigin * offsets[i].y;
                        vec3 sampleDirection = normalize(ray.direction
                                + ray.dxDirection * offsets[i].x + ray.dyDirection * offsets[i].y);
                        float sampleDenominator = dot(faceNormal, sampleDirection);
                        if (abs(sampleDenominator) < 0.15) return false;
                        vec3 sampleHit = sampleOrigin + sampleDirection * distances[i];
                        if (i == 0) planeOffset = dot(faceNormal, sampleHit);
                        else if (abs(dot(faceNormal, sampleHit) - planeOffset) > planeTolerance) return false;
                        float predictedDistance = (planeOffset - dot(faceNormal, sampleOrigin)) / sampleDenominator;
                        if (predictedDistance <= 0.0 || abs(predictedDistance - distances[i]) > planeTolerance)
                            return false;
                    }

                    float centerDistance = (planeOffset - dot(faceNormal, ray.origin)) / faceDenominator;
                    if (centerDistance <= 0.0 || centerDistance > 127.9) return false;
                    vec3 minColor = min(min(color00, color10), min(color01, color11));
                    vec3 maxColor = max(max(color00, color10), max(color01, color11));
                    float colorRange = max(maxColor.r - minColor.r,
                            max(maxColor.g - minColor.g, maxColor.b - minColor.b));
                    float colorScale = max(maxColor.r, max(maxColor.g, maxColor.b));
                    if (colorRange > max(0.08, 0.45 * colorScale)) return false;

                    vec3 top = mix(color00, color10, blend.x);
                    vec3 bottom = mix(color01, color11, blend.x);
                    reflection = vec4(mix(top, bottom, blend.y), 1.0);
                    return true;
                }
                """;
        if (!GeometryReflectionShader.distantSsrEnabled()) return shader;
        boolean proof = Boolean.getBoolean("metallum.reflection.water.distantSsrProof");
        if (proof) {
            shader = shader.replace("out vec4 reflection) {", "out vec4 reflection, out bool distantSsrAccepted) {")
                    .replace("reflection = vec4(0.0);", "reflection = vec4(0.0); distantSsrAccepted = false;");
        }
        return shader.replace("sampleData.a <= 6.0", "sampleData.a <= 70.0")
                .replace("faceClass > 6u", "faceClass > 70u")
                .replace("if (!allHits || face00", """
                    if (face00 > 6u && face10 > 6u && face01 > 6u && face11 > 6u) {
                        float nearest = min(min(distance00, distance10), min(distance01, distance11));
                        float farthest = max(max(distance00, distance10), max(distance01, distance11));
                        if (farthest - nearest > max(1.0, nearest * 0.06)) return false;
                        vec4 s00 = vec4(color00, float(face00 - 6u) / 64.0);
                        vec4 s10 = vec4(color10, float(face10 - 6u) / 64.0);
                        vec4 s01 = vec4(color01, float(face01 - 6u) / 64.0);
                        vec4 s11 = vec4(color11, float(face11 - 6u) / 64.0);
                        reflection = mix(mix(s00, s10, blend.x), mix(s01, s11, blend.x), blend.y);
                        return true;
                    }
                    if (!allHits || face00""".replace("return true;",
                            proof ? "distantSsrAccepted = true; return true;" : "return true;"));
    }
}
