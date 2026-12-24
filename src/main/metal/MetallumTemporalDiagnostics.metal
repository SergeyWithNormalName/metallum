#include <metal_stdlib>
using namespace metal;

struct MetallumTemporalVertexOut {
    float4 position [[position]];
};

struct MetallumTemporalUniforms {
    float4x4 currentView;
    float4x4 currentProjection;
    float4x4 inverseCurrentView;
    float4x4 inverseCurrentProjection;
    float4x4 previousView;
    float4x4 previousProjection;
    float4x4 inversePreviousJitteredProjection;
    float4 cameraDelta;
    float2 renderExtent;
    float2 jitter;
    float2 previousJitter;
    float2 previousRenderExtent;
    uint resetMask;
    uint previousDepthValid;
    uint reserved0;
    uint reserved1;
};

struct MetallumTemporalOutputs {
    float2 motion [[color(0)]];
    float reactive [[color(1)]];
    float classification [[color(2)]];
};

struct MetallumMotionValidationInput {
    float4 currentClip;
    float4 previousClip;
    uint invalidDepth;
    uint reserved;
};

struct MetallumMotionValidationOutput {
    float2 motion;
    float reactive;
    float reserved;
};

inline float2 metallum_motion_pixels(
    float2 currentNdc,
    float2 previousNdc,
    float2 renderExtent
) {
    float2 ndcDelta = previousNdc - currentNdc;
    return float2(
        ndcDelta.x * (0.5f * renderExtent.x),
        -ndcDelta.y * (0.5f * renderExtent.y)
    );
}

// The frame packet projection precedes SPIRV-Cross's clip-space Y flip.
// Raster NDC and packet projection NDC therefore differ only by their Y sign.
inline float2 metallum_temporal_flip_y(float2 ndc) {
    return float2(ndc.x, -ndc.y);
}

inline float2 metallum_temporal_previous_raster_ndc(
    float2 previousNdc, float2 jitter, float2 extent
) {
    return previousNdc - jitter * 2.0f / extent;
}

inline float2 metallum_temporal_raster_pixel(float2 ndc, float2 extent) {
    return float2((ndc.x * 0.5f + 0.5f) * extent.x,
                  (1.0f - ndc.y) * 0.5f * extent.y);
}

inline bool metallum_temporal_depth_matches(
    float recordedDepth,
    float2 rasterNdc,
    float expectedViewDepth,
    float tolerance,
    bool sky,
    constant MetallumTemporalUniforms& uniforms
) {
    if (sky) {
        return recordedDepth == 0.0f;
    }
    if (!isfinite(recordedDepth) || recordedDepth <= 0.0f || recordedDepth >= 1.0f) {
        return false;
    }
    float4 recordedView = uniforms.inversePreviousJitteredProjection
        * float4(metallum_temporal_flip_y(rasterNdc), recordedDepth, 1.0f);
    return all(isfinite(recordedView)) && abs(recordedView.w) >= 1.0e-7f
        && abs(abs(recordedView.z / recordedView.w) - expectedViewDepth) <= tolerance;
}

vertex MetallumTemporalVertexOut metallum_temporal_diagnostic_vs(uint vertexId [[vertex_id]]) {
    float2 positions[3] = {
        float2(-1.0f, -1.0f),
        float2(3.0f, -1.0f),
        float2(-1.0f, 3.0f)
    };
    MetallumTemporalVertexOut output;
    output.position = float4(positions[vertexId], 0.0f, 1.0f);
    return output;
}

inline MetallumTemporalOutputs metallum_temporal_motion(
    MetallumTemporalVertexOut input, float depth, float lodInvZ,
    texture2d<float, access::read> previousDepthTexture,
    constant MetallumTemporalUniforms& uniforms
) {
    MetallumTemporalOutputs output;
    uint2 pixel = uint2(input.position.xy);
    // Global reset check
    if (uniforms.resetMask != 0u) {
        output.motion = float2(0.0f);
        output.reactive = 1.0f;
        output.classification = 1.0f / 255.0f; // 1: reset
        return output;
    }
    if (!isfinite(depth) || depth < 0.0f || depth >= 1.0f) {
        output.motion = float2(0.0f);
        output.reactive = 1.0f;
        output.classification = 2.0f / 255.0f; // 2: sky/invalid depth
        return output;
    }

    bool sky = depth == 0.0f && lodInvZ == 0.0f;
    // Current NDC coordinate of the pixel
    float2 currentNdc = float2(
        (input.position.x / uniforms.renderExtent.x) * 2.0f - 1.0f,
        1.0f - (input.position.y / uniforms.renderExtent.y) * 2.0f
    );

    // With the geometry clip-space Y flip, a positive logical jitter moves
    // raster NDC by (-2*jx/W, -2*jy/H). Undo that shift before static
    // reprojection; applying the signs below in reverse injects up to two
    // jitter samples of false camera motion every frame.
    float2 currentNdcUnjittered = float2(
        currentNdc.x + uniforms.jitter.x * 2.0f / uniforms.renderExtent.x,
        currentNdc.y + uniforms.jitter.y * 2.0f / uniforms.renderExtent.y
    );

    // Reconstruct camera space position from depth. For the sky use the
    // direction at infinity, removing view translation and camera delta.
    float4 currentLocalH = uniforms.inverseCurrentProjection * float4(metallum_temporal_flip_y(currentNdc), depth, 1.0f);
    // The inverse perspective projection returns a ray with z = -1.
    // Its homogeneous W controls parallax, even beyond the vanilla far plane.
    if (lodInvZ > 0.0f) currentLocalH.w = lodInvZ;
    if (!all(isfinite(currentLocalH)) || (!sky && abs(currentLocalH.w) < 1.0e-7f)) {
        output.motion = float2(0.0f);
        output.reactive = 1.0f;
        output.classification = 4.0f / 255.0f; // 4: other invalid
        return output;
    }
    float4 previousView;
    if (sky) {
        float4 nearH = uniforms.inverseCurrentProjection * float4(metallum_temporal_flip_y(currentNdc), 1.0f, 1.0f);
        // Homogeneous far-minus-near supports both finite and infinite far planes.
        float3 eyeRay = currentLocalH.xyz * nearH.w - nearH.xyz * currentLocalH.w;
        float4 worldRay = uniforms.inverseCurrentView * float4(eyeRay, 0.0f);
        previousView = uniforms.previousView * worldRay;
    } else {
        float3 currentLocal = currentLocalH.xyz / currentLocalH.w;
        float3 worldRelative = (uniforms.inverseCurrentView * float4(currentLocal, 1.0f)).xyz;
        previousView = uniforms.previousView * float4(worldRelative + uniforms.cameraDelta.xyz, 1.0f);
    }

    // Project to previous clip space
    float4 previousClip = uniforms.previousProjection * previousView;
    if (!all(isfinite(previousClip)) || previousClip.w < 1.0e-7f
        || (!sky && abs(previousView.w) < 1.0e-7f)) {
        output.motion = float2(0.0f);
        output.reactive = 1.0f;
        output.classification = 4.0f / 255.0f; // 4: other invalid
        return output;
    }
    float2 previousNdc = metallum_temporal_flip_y(previousClip.xy / previousClip.w);
    float expectedPreviousViewDepth = sky ? 0.0f : abs(previousView.z / previousView.w);

    // Compute motion vectors
    output.motion = metallum_motion_pixels(currentNdcUnjittered, previousNdc, uniforms.renderExtent);

    // The stored depth belongs to the previous *jittered* raster.  Motion is
    // deliberately measured between unjittered frames, so shift the previous
    // location back to the raster coordinate only for the depth lookup.
    float2 previousNdcJittered = metallum_temporal_previous_raster_ndc(
        previousNdc, uniforms.previousJitter, uniforms.previousRenderExtent
    );
    float2 previousPixel = metallum_temporal_raster_pixel(previousNdcJittered, uniforms.previousRenderExtent);
    bool outOfBounds = previousNdc.x < -1.0f || previousNdc.x > 1.0f
        || previousNdc.y < -1.0f || previousNdc.y > 1.0f
        || any(previousPixel < 0.0f) || any(previousPixel >= uniforms.previousRenderExtent);
    if (outOfBounds) {
        output.reactive = 1.0f;
        output.classification = 3.0f / 255.0f; // 3: out-of-frame
        output.motion = float2(0.0f);
    } else {
        bool valid = all(isfinite(output.motion)) && (sky
            ? uniforms.previousDepthValid != 0u
            : isfinite(expectedPreviousViewDepth) && expectedPreviousViewDepth > 0.0f);
        float reactive = 0.0f;
        if (valid && uniforms.previousDepthValid != 0u) {
            uint2 previousPixelCoordinate = uint2(previousPixel);
            // Compare in view-space distance, not non-linear reversed-Z.  At
            // long range a fixed normalized-depth epsilon covers many blocks,
            // allowing a reprojected neighbour to contaminate history.  The
            // lower bound absorbs float/raster quantization; the relative
            // allowance is capped at one quarter of a Minecraft block so a
            // distinct voxel surface cannot become a valid history match.
            float viewDepthTolerance = min(
                0.25f,
                max(0.03125f, expectedPreviousViewDepth * 0.001f)
            );
            bool depthMatches = metallum_temporal_depth_matches(
                previousDepthTexture.read(previousPixelCoordinate).x, previousNdcJittered,
                expectedPreviousViewDepth, viewDepthTolerance, sky, uniforms
            );
            if (!depthMatches && all(uniforms.previousRenderExtent == uniforms.renderExtent)
                && all(abs(output.motion) <= 0.0625f)
                && any(previousPixelCoordinate != pixel)
                && all(abs(int2(previousPixelCoordinate) - int2(pixel)) <= 1)
                && any(abs(uniforms.jitter - uniforms.previousJitter) > 0.0625f)) {
                // A nearly stationary surface can cross a texel solely due to
                // jitter. Accept only the original pixel as supporting evidence
                // and keep a reactive weight on that uncertain edge.
                depthMatches = metallum_temporal_depth_matches(
                    previousDepthTexture.read(pixel).x, currentNdc,
                    expectedPreviousViewDepth, viewDepthTolerance, sky, uniforms
                );
                reactive = depthMatches ? 0.35f : 0.0f;
            }
            // A depth mismatch does not invalidate a finite projection of
            // world geometry. MetalFX resolves its disocclusion using the
            // world depth and motion. Keep rejecting sky over old geometry.
            valid = depthMatches || !sky;
        }
        output.reactive = valid ? reactive : 1.0f;
        output.classification = sky ? (2.0f / 255.0f) : valid ? 0.0f : (4.0f / 255.0f);
        if (!valid) {
            output.motion = float2(0.0f);
        }
    }

    return output;
}

fragment MetallumTemporalOutputs metallum_temporal_diagnostic_fs(
    MetallumTemporalVertexOut input [[stage_in]],
    texture2d<float, access::read> depthTexture [[texture(0)]],
    texture2d<float, access::read> previousDepthTexture [[texture(1)]],
    constant MetallumTemporalUniforms& uniforms [[buffer(0)]]
) {
    return metallum_temporal_motion(input, depthTexture.read(uint2(input.position.xy)).x, 0.0f,
                                    previousDepthTexture, uniforms);
}

// DH 3.4.1 compositeFragUniformBlock. DH uploads 88 bytes without
// trailing std140 padding. Its inverse is homogeneous, not unit-scaled.
struct MetallumLodComposite {
    packed_float4 inverse[4];
    float fadeStart, fadeEnd;
    uint farFade, reverseZ, zeroToOne, coverage;
};
static_assert(sizeof(MetallumLodComposite) == 88, "DH composite layout");

fragment MetallumTemporalOutputs metallum_temporal_lod_fs(
    MetallumTemporalVertexOut input [[stage_in]],
    texture2d<float, access::read> depthTexture [[texture(0)]],
    texture2d<float, access::read> previousDepthTexture [[texture(1)]],
    depth2d<float, access::read> lodDepth [[texture(2)]],
    constant MetallumTemporalUniforms& uniforms [[buffer(0)]],
    constant MetallumLodComposite& lod [[buffer(1)]]
) {
    uint2 pixel = uint2(input.position.xy);
    float depth = depthTexture.read(pixel).x;
    float lodInvZ = 0.0f;
    if (depth == 0.0f) {
        float d = lodDepth.read(pixel);
        if (d >= 0.0f && d <= 1.0f && d != (lod.reverseZ ? 0.0f : 1.0f)) {
            // Match the composite's top-left UVs.
            float2 xy = input.position.xy * (2.0f / uniforms.renderExtent) - 1.0f;
            float z = lod.zeroToOne ? d : 2.0f * d - 1.0f;
            float w = dot(float4(lod.inverse[0].w, lod.inverse[1].w,
                                 lod.inverse[2].w, lod.inverse[3].w), float4(xy, z, 1.0f));

            // DH scales the entire inverse view-projection. Its first two
            // columns span the camera plane. Project the center ray onto the
            // plane normal to recover the scale without counting jitter or
            // assuming a particular FOV. Only W / scale is reciprocal view Z.
            float3 axis = cross(float3(lod.inverse[0].xyz), float3(lod.inverse[1].xyz));
            float scale = abs(dot(axis, float3(lod.inverse[3].xyz)))
                * rsqrt(max(dot(axis, axis), 1.0e-20f));
            if (w > 0.0f && w < scale) lodInvZ = w / scale;
        }
    }
    return metallum_temporal_motion(input, depth, lodInvZ, previousDepthTexture, uniforms);
}

kernel void metallum_motion_vector_validate(
    const device MetallumMotionValidationInput* inputs [[buffer(0)]],
    device MetallumMotionValidationOutput* outputs [[buffer(1)]],
    constant float2& renderExtent [[buffer(2)]],
    constant uint& resetMask [[buffer(3)]],
    constant float2& jitter [[buffer(4)]],
    constant float2& prevJitter [[buffer(5)]],
    uint index [[thread_position_in_grid]]
) {
    MetallumMotionValidationInput input = inputs[index];
    MetallumMotionValidationOutput output;
    bool invalid = resetMask != 0u || input.invalidDepth != 0u
        || !all(isfinite(input.currentClip)) || !all(isfinite(input.previousClip))
        || abs(input.currentClip.w) < 1.0e-7f || abs(input.previousClip.w) < 1.0e-7f;
    if (invalid) {
        output.motion = float2(0.0f);
        output.reactive = 1.0f;
    } else {
        float2 currentNdc = input.currentClip.xy / input.currentClip.w;
        float2 currentNdcUnjittered = float2(
            currentNdc.x + jitter.x * 2.0f / renderExtent.x,
            currentNdc.y - jitter.y * 2.0f / renderExtent.y
        );
        float2 previousNdc = input.previousClip.xy / input.previousClip.w;
        float2 previousNdcUnjittered = float2(
            previousNdc.x + prevJitter.x * 2.0f / renderExtent.x,
            previousNdc.y - prevJitter.y * 2.0f / renderExtent.y
        );
        output.motion = metallum_motion_pixels(currentNdcUnjittered, previousNdcUnjittered, renderExtent);
        output.reactive = all(isfinite(output.motion)) ? 0.0f : 1.0f;
        if (output.reactive != 0.0f) {
            output.motion = float2(0.0f);
        }
    }
    output.reserved = 0.0f;
    outputs[index] = output;
}

struct MetallumReprojectionValidationInput {
    float2 pixelCoord;
    float depth;
    uint reserved;
    float2 expectedPreviousPixel;
};

kernel void metallum_reprojection_validate(
    const device MetallumReprojectionValidationInput* inputs [[buffer(0)]],
    device MetallumMotionValidationOutput* outputs [[buffer(1)]],
    constant MetallumTemporalUniforms& uniforms [[buffer(2)]],
    uint index [[thread_position_in_grid]]
) {
    MetallumReprojectionValidationInput input = inputs[index];
    MetallumMotionValidationOutput output;
    output.reserved = 0.0f;

    float depth = input.depth;
    if (uniforms.resetMask != 0u || !isfinite(depth) || depth <= 0.0f || depth >= 1.0f) {
        output.motion = float2(0.0f);
        output.reactive = 1.0f;
    } else {
        // Current NDC coordinate of the pixel
        float2 currentNdc = float2(
            (input.pixelCoord.x / uniforms.renderExtent.x) * 2.0f - 1.0f,
            1.0f - (input.pixelCoord.y / uniforms.renderExtent.y) * 2.0f
        );

        // See metallum_temporal_diagnostic_fs for the right-handed jitter
        // convention used by the Minecraft projection matrix.
        float2 currentNdcUnjittered = float2(
            currentNdc.x + uniforms.jitter.x * 2.0f / uniforms.renderExtent.x,
            currentNdc.y + uniforms.jitter.y * 2.0f / uniforms.renderExtent.y
        );

        // Reconstruct camera space position from depth
        float4 currentLocalH = uniforms.inverseCurrentProjection * float4(metallum_temporal_flip_y(currentNdc), depth, 1.0f);
        if (!isfinite(currentLocalH.w) || abs(currentLocalH.w) < 1.0e-7f) {
            output.motion = float2(0.0f);
            output.reactive = 1.0f;
        } else {
            float3 currentLocal = currentLocalH.xyz / currentLocalH.w;

            // Static terrain reprojection
            float3 worldRelativeCurrent = (uniforms.inverseCurrentView * float4(currentLocal, 1.0f)).xyz;
            float3 previousRelative = worldRelativeCurrent + uniforms.cameraDelta.xyz;

            // Project to previous clip space
            float4 previousClip = uniforms.previousProjection * uniforms.previousView * float4(previousRelative, 1.0f);
            if (!all(isfinite(previousClip)) || abs(previousClip.w) < 1.0e-7f) {
                output.motion = float2(0.0f);
                output.reactive = 1.0f;
            } else {
                float2 previousNdc = metallum_temporal_flip_y(previousClip.xy / previousClip.w);

                float2 previousRaster = metallum_temporal_previous_raster_ndc(
                    previousNdc, uniforms.previousJitter, uniforms.previousRenderExtent
                );
                float2 previousPixel = metallum_temporal_raster_pixel(previousRaster, uniforms.previousRenderExtent);
                output.reserved = length(previousPixel - input.expectedPreviousPixel);
                // Compute motion vectors
                output.motion = metallum_motion_pixels(currentNdcUnjittered, previousNdc, uniforms.renderExtent);
                output.reactive = all(isfinite(output.motion)) ? 0.0f : 1.0f;
                if (output.reactive != 0.0f) {
                    output.motion = float2(0.0f);
                }
            }
        }
    }
    outputs[index] = output;
}

kernel void metallum_temporal_mask_first_person(
    depth2d<float, access::read> postHandDepth [[texture(0)]],
    texture2d<float, access::read> worldMotion [[texture(1)]],
    texture2d<float, access::read> worldReactive [[texture(2)]],
    texture2d<float, access::write> temporalMotion [[texture(3)]],
    texture2d<float, access::write> temporalReactive [[texture(4)]],
    uint2 pixel [[thread_position_in_grid]]
) {
    bool hand = postHandDepth.read(pixel) > 0.0f;
    temporalMotion.write(hand ? float4(0.0f) : worldMotion.read(pixel), pixel);
    temporalReactive.write(hand ? float4(1.0f) : worldReactive.read(pixel), pixel);
}
