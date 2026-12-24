#ifdef __METAL_VERSION__
#define vec2 float2
#define vec3 float3
#define ivec3 int3
#endif

// A world-anchored, downward-moving pattern shared by the two terrain backends.
vec2 metallumWaterfallMotionV1(vec3 relativeWorld, ivec3 cameraBlock, vec2 screenUp,
        float time, float weight, vec2 extent) {
    // Whole turns across the 256-block period keep the pattern continuous at the wrap.
    const float toRadians = 6.28318530718;
    vec3 position = vec3(cameraBlock & ivec3(255)) + relativeWorld;
    float broad = sin(toRadians * fract(dot(position, vec3(61.0, 43.0, 47.0) / 256.0) + time * 0.72));
    float fine = sin(toRadians * fract(dot(position, vec3(-115.0, 91.0, 131.0) / 256.0)
            + time * 1.51 + broad * 0.14));
    vec2 screenRight = vec2(-screenUp.y, screenUp.x);
    return (screenRight * (0.68 * broad + 0.24 * fine) + screenUp * (0.27 * fine))
            * (0.019 * min(extent.x, extent.y) * weight);
}

// Window depth is affine across a rasterized face. Use the farthest depth the
// plane can have under a bilinear footprint, including on oblique waterfalls.
float metallumWaterfallPlaneDepthV1(float fragmentDepth, vec2 depthGradient, vec2 offsetPixels) {
    return fragmentDepth + dot(depthGradient, offsetPixels)
            - dot(abs(depthGradient), vec2(1.0));
}

float metallumWaterfallVisibilityV1(vec3 viewPosition, vec3 flatNormal) {
    float distance = length(viewPosition);
    float facing = abs(dot(viewPosition, flatNormal)) / max(distance, 0.001);
    return smoothstep(0.30, 0.90, distance) * (1.0 - smoothstep(16.0, 44.0, distance))
            * smoothstep(0.12, 0.50, facing);
}

float metallumWaterfallBorderV1(vec2 pixel, vec2 extent) {
    vec2 border = min(pixel, extent - pixel);
    return smoothstep(1.0, 5.0, min(border.x, border.y));
}

#ifdef __METAL_VERSION__
#undef ivec3
#undef vec3
#undef vec2
#endif
