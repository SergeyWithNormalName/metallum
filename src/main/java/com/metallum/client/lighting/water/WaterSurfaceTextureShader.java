package com.metallum.client.lighting.water;

/** Water-only atlas resampling for the shared Sodium terrain shader. */
public final class WaterSurfaceTextureShader {
    private WaterSurfaceTextureShader() { }

    public static final String HELPERS = """
        // A rect is (u0, v0, u1, v1); a zero rect fails closed after atlas reload.
        vec4 metallumWaterSpriteRectV1(vec2 uv) {
            vec4 stillRect = metallumEnvironment.waterStillSpriteUv;
            vec4 flowRect = metallumEnvironment.waterFlowSpriteUv;
            if (all(greaterThan(stillRect.zw, stillRect.xy))
                    && all(greaterThanEqual(uv, stillRect.xy))
                    && all(lessThanEqual(uv, stillRect.zw))) return stillRect;
            if (all(greaterThan(flowRect.zw, flowRect.xy))
                    && all(greaterThanEqual(uv, flowRect.xy))
                    && all(lessThanEqual(uv, flowRect.zw))) return flowRect;
            return vec4(0.0);
        }

        // Return xy = wrapped atlas UV, z = 1 when it is safe to resample. Derivatives
        // are those of the unwarped mapping, evaluated before divergent material gates.
        vec3 metallumWaterWarpSpriteUvV1(vec2 uv, vec2 uvOffset, vec4 rect,
                vec2 pixelSize, vec2 uvDx, vec2 uvDy) {
            vec2 span = rect.zw - rect.xy;
            if (any(lessThanEqual(span, vec2(0.0)))
                    || any(lessThan(uv, rect.xy)) || any(greaterThan(uv, rect.zw))
                    || any(lessThanEqual(pixelSize, vec2(0.0)))
                    || any(isnan(uvOffset)) || any(isinf(uvOffset))
                    || dot(uvOffset / pixelSize, uvOffset / pixelSize) < 0.000001)
                return vec3(uv, 0.0);
            float footprint = max(length(uvDx / pixelSize), length(uvDy / pixelSize));
            float mip = max(0.0, ceil(log2(max(footprint, 1.0))));
            // Account for the filtered mip footprint and the RGSS subpixel taps.
            // Fall back to the original sample when the sprite is too small to protect.
            vec2 inset = pixelSize * (1.0 + 0.75 * exp2(mip));
            if (any(greaterThanEqual(inset * 2.0, span * 0.8))) return vec3(uv, 0.0);
            vec2 local = fract((uv - rect.xy + uvOffset) / span);
            vec2 warped = clamp(rect.xy + local * span, rect.xy + inset, rect.zw - inset);
            return vec3(warped, 1.0);
        }

        // Preserve Sodium's nearest/RGSS sampling policy with the original gradients.
        // The atlas itself remains live, including Minecraft's animated water frames.
        vec4 metallumWaterTextureSampleV1(vec2 uv, vec2 du, vec2 dv) {
            vec2 pixelSize = u_TexelSize;
            vec2 screenSize = max(sqrt(du * du + dv * dv), vec2(0.00000001));
            vec4 nearestColor = sampleNearest(u_BlockTex, uv, pixelSize, du, dv, screenSize);
            if (!u_UseRGSS) return nearestColor;
            float minPixel = min(pixelSize.x, pixelSize.y);
            float maxTexel = max(screenSize.x, screenSize.y);
            float blend = smoothstep(minPixel, minPixel * 2.0, maxTexel);
            float minDerivative = min(length(du), length(dv));
            float maxDerivative = max(length(du), length(dv));
            float mip = max(0.0, log2(max(sqrt(minDerivative * maxDerivative) / minPixel, 1.0)));
            const vec2 offsets[4] = vec2[](
                    vec2(0.125, 0.375), vec2(-0.125, -0.375),
                    vec2(0.375, -0.125), vec2(-0.375, 0.125));
            vec4 rgss = vec4(0.0);
            for (int i = 0; i < 4; ++i) {
                rgss += metallumMaterialDecodeColor(textureLod(u_BlockTex,
                        uv + offsets[i] * pixelSize, mip));
            }
            return mix(nearestColor, rgss * 0.25, blend);
        }

        // Convert surface displacement to the fragment's pixel basis. Both sprite sampling
        // and the depth-checked scene sample use this vector, including at grazing angles.
        vec2 metallumWaterDisplacementPixelsV1(vec2 slope, vec2 worldDx, vec2 worldDy) {
            float determinant = worldDx.x * worldDy.y - worldDx.y * worldDy.x;
            if (abs(determinant) <= max(1e-12, 1e-4 * length(worldDx) * length(worldDy)))
                return vec2(0.0);

            vec2 worldOffset = -slope * 6.0;
            worldOffset *= min(1.0, 0.25 / max(length(worldOffset), 0.000001));
            vec2 pixels = vec2(
                    worldOffset.x * worldDy.y - worldOffset.y * worldDy.x,
                    worldDx.x * worldOffset.y - worldDx.y * worldOffset.x) / determinant;
            uvec2 extent = metallumLighting.extentAndClusterCap.xy;
            float maxPixels = float(min(extent.x, extent.y)) * 0.025;
            return pixels * min(1.0, maxPixels / max(length(pixels), 0.0001));
        }
        """;
}
