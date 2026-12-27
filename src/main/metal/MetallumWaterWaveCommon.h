// Shared by the surface normals, terrain caustics and the underwater volume.
#ifdef __METAL_VERSION__
#define vec2 float2
#define vec3 float3
#define ivec2 int2
#endif

// Shared range of the focused light, measured vertically from the surface.
// Incident light and view-path absorption are already applied by each pass.
// Keep in sync with WaterCausticsPolicy.evaluateDepthAttenuation.
float metallumWaterLightRangeV1(float depth) {
    return 1.0 - smoothstep(12.0, 30.0, depth);
}

float metallumWaterHashV1(ivec2 cell, int periodMask) {
    ivec2 wrapped = cell & ivec2(periodMask);
    uint hash = uint(wrapped.x) * 0x9e3779b9u
            + uint(wrapped.y) * 0x85ebca6bu;
    hash = (hash ^ (hash >> 16u)) * 0x7feb352du;
    hash = (hash ^ (hash >> 15u)) * 0x846ca68bu;
    return float((hash ^ (hash >> 16u)) & 0x00ffffffu)
            * 0.000000059604644775390625;
}

float metallumWaterValueNoiseV1(vec2 position, int periodMask) {
    ivec2 cell = ivec2(floor(position));
    vec2 fraction = fract(position);
    vec2 fade = fraction * fraction * (3.0 - 2.0 * fraction);
    float a = metallumWaterHashV1(cell, periodMask);
    float b = metallumWaterHashV1(cell + ivec2(1, 0), periodMask);
    float c = metallumWaterHashV1(cell + ivec2(0, 1), periodMask);
    float d = metallumWaterHashV1(cell + ivec2(1, 1), periodMask);
    return mix(mix(a, b, fade.x), mix(c, d, fade.x), fade.y);
}

struct MetallumWaterWaveStateV1 {
    vec2 totalSlope;
    float crest;
    float causticFocusing;
    vec3 causticRidges;
};

MetallumWaterWaveStateV1 metallumEvaluateWaterWavesCoreV1(
        vec2 waterWorldPosition, float time, float waveScale, float waveSpeed, bool legacy) {
    waterWorldPosition *= waveScale;
    time *= waveSpeed;
    if (legacy) {
        float macroNoise1 = metallumWaterValueNoiseV1(
                waterWorldPosition * 0.0625 + vec2(time * 0.08, -time * 0.06), 255);
        float macroNoise2 = metallumWaterValueNoiseV1(
                waterWorldPosition.yx * 0.0625 + vec2(-time * 0.07, time * 0.09) + vec2(17.3, 31.7), 255);
        vec2 domainWarp = vec2(macroNoise1 - 0.5, macroNoise2 - 0.5) * 3.2;
        vec2 warpedPos = waterWorldPosition + domainWarp;

        float phase1 = dot(warpedPos, vec2(0.7071, 0.7071)) * 0.28 + time * 1.25;
        float phase2 = dot(warpedPos, vec2(-0.5000, 0.8660)) * 0.42 - time * 1.05;
        float phase3 = dot(warpedPos, vec2(0.9239, -0.3827)) * 0.65 + time * 1.60;

        float medNoise = metallumWaterValueNoiseV1(
                warpedPos * 0.25 + vec2(-time * 0.20, time * 0.15), 255);
        float medCentered = medNoise - 0.5;

        float wave1 = sin(phase1 + medCentered * 1.8);
        float wave2 = cos(phase2 - medCentered * 1.4);
        float wave3 = sin(phase3 + medCentered * 1.2);

        float slopeX = wave1 * 0.7071 - wave2 * 0.5000 + wave3 * 0.9239;
        float slopeZ = wave1 * 0.7071 + wave2 * 0.8660 - wave3 * 0.3827;

        float microNoise1 = metallumWaterValueNoiseV1(
                warpedPos * 0.65 + vec2(time * 0.45, time * 0.35), 255);
        float microNoise2 = metallumWaterValueNoiseV1(
                warpedPos.yx * 0.65 + vec2(-time * 0.40, time * 0.50) + vec2(43.1, 19.4), 255);
        vec2 microSlope = vec2(microNoise1 - 0.5, microNoise2 - 0.5) * 0.65;

        float localAmplitude = mix(0.055, 0.095, macroNoise1);
        vec2 totalSlope = (vec2(slopeX, slopeZ) * 0.60 + microSlope) * localAmplitude;
        float crest = clamp((wave1 * 0.35 + wave2 * 0.30 + wave3 * 0.30 + medCentered * 0.40 - 0.28) * 3.2, 0.0, 1.0);

        float ridge1 = 1.0 - abs(wave1 + wave2 * 0.65);
        float ridge2 = 1.0 - abs(wave2 + wave3 * 0.65);
        float ridge3 = 1.0 - abs(wave3 + wave1 * 0.65);
        float focus1 = max(ridge1, 0.0);
        float focus2 = max(ridge2, 0.0);
        float focus3 = max(ridge3, 0.0);
        float rawFocus = (focus1 * focus1 * 0.45 + focus2 * focus2 * 0.35 + focus3 * focus3 * 0.20);
        rawFocus = rawFocus * (2.2 + localAmplitude * 10.0) + crest * 0.45;

        MetallumWaterWaveStateV1 state;
        state.totalSlope = totalSlope;
        state.crest = crest;
        state.causticFocusing = rawFocus;
        state.causticRidges = vec3(focus1, focus2, focus3);
        return state;
    }
    float macroNoise1 = metallumWaterValueNoiseV1(
            waterWorldPosition * 0.0625 + vec2(time * 0.08, -time * 0.06), 255);
    float macroNoise2 = metallumWaterValueNoiseV1(
            waterWorldPosition.yx * 0.0625 + vec2(-time * 0.07, time * 0.09) + vec2(17.3, 31.7), 255);
    vec2 domainWarp = vec2(macroNoise1 - 0.5, macroNoise2 - 0.5) * 2.2;
    vec2 warpedPos = waterWorldPosition + domainWarp;

    float phase1 = dot(warpedPos, vec2(0.7071, 0.7071)) * 0.36 + time * 1.20;
    float phase2 = dot(warpedPos, vec2(-0.5000, 0.8660)) * 0.58 - time * 1.45;
    float phase3 = dot(warpedPos, vec2(0.9239, -0.3827)) * 0.90 + time * 1.85;

    float medNoise = metallumWaterValueNoiseV1(
            warpedPos * 0.32 + vec2(-time * 0.22, time * 0.17), 255);
    float medCentered = medNoise - 0.5;

    float wave1 = sin(phase1 + medCentered * 1.8);
    float wave2 = cos(phase2 - medCentered * 1.4);
    float wave3 = sin(phase3 + medCentered * 1.2);

    float slopeX = wave1 * 0.7071 - wave2 * 0.5000 + wave3 * 0.9239;
    float slopeZ = wave1 * 0.7071 + wave2 * 0.8660 - wave3 * 0.3827;

    float microNoise1 = metallumWaterValueNoiseV1(
            warpedPos * 1.35 + vec2(time * 0.55, time * 0.43), 255);
    float microNoise2 = metallumWaterValueNoiseV1(
            warpedPos.yx * 1.65 + vec2(-time * 0.48, time * 0.62) + vec2(43.1, 19.4), 255);
    vec2 microSlope = vec2(microNoise1 - 0.5, microNoise2 - 0.5) * 0.42;

    float localAmplitude = mix(0.038, 0.068, macroNoise1);
    vec2 totalSlope = (vec2(slopeX, slopeZ) * 0.44 + microSlope) * localAmplitude;
    float crest = clamp((wave1 * 0.35 + wave2 * 0.30 + wave3 * 0.30 + medCentered * 0.40 - 0.28) * 3.2, 0.0, 1.0);

    float ridge1 = 1.0 - abs(wave1 + wave2 * 0.65);
    float ridge2 = 1.0 - abs(wave2 + wave3 * 0.65);
    float ridge3 = 1.0 - abs(wave3 + wave1 * 0.65);
    float focus1 = max(ridge1, 0.0);
    float focus2 = max(ridge2, 0.0);
    float focus3 = max(ridge3, 0.0);
    float rawFocus = (focus1 * focus1 * 0.45 + focus2 * focus2 * 0.35 + focus3 * focus3 * 0.20);
    rawFocus = rawFocus * (2.2 + localAmplitude * 10.0) + crest * 0.45;

    MetallumWaterWaveStateV1 state;
    state.totalSlope = totalSlope;
    state.crest = crest;
    state.causticFocusing = rawFocus;
    state.causticRidges = vec3(focus1, focus2, focus3);
    return state;
}

// Evaluate the same wave normal on both windings of the water surface.
vec3 metallumApplyWaterWaveSlopeV1(vec3 surfaceNormal, vec2 slope, float distortion, float crestBlend) {
    float side = surfaceNormal.y < 0.0 ? -1.0 : 1.0;
    vec3 upperNormal = normalize(surfaceNormal * side + vec3(slope.x, 0.0, slope.y) * distortion);
    return side * normalize(mix(upperNormal, vec3(0.0, 1.0, 0.0), crestBlend));
}

// Give the fogged underside an even body while retaining style-dependent transmission.
float metallumUnderwaterSurfaceCoverageV1(float transmission) {
    return mix(0.88, 0.76, clamp(transmission, 0.0, 1.0));
}

vec3 metallumWaterRefractedSunV1(vec3 toLightWorld) {
    float sunY = clamp(toLightWorld.y, 0.0, 1.0);
    float refractedY = sqrt(max(1.0 - 0.5625 * (1.0 - sunY * sunY), 0.4375));
    vec2 refractedXZ = toLightWorld.xz * 0.75;
    return vec3(refractedXZ.x, refractedY, refractedXZ.y);
}

#ifdef __METAL_VERSION__
#undef ivec2
#undef vec3
#undef vec2
#endif
