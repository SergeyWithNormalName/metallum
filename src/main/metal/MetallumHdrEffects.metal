#include <metal_stdlib>
using namespace metal;

#include "MetallumWaterWaveCommon.h"
#include "MetallumColorGradingCommon.metalh"

struct HdrVertexOut {
  float4 position [[position]];
  float2 uv;
};

struct HdrExtractUniforms {
  uint sourceEncoding;
  uint semanticAvailable;
  uint2 sourceSize;
  uint histogramEnabled;
  uint _padding0;
};

struct HdrUiBackdropUniforms {
  uint sourceEncoding;
};

struct HdrUiCompareUniforms {
  uint sourceEncoding;
  uint seededUiAvailable;
  uint scaleScene;
  uint _padding0;
};

struct HdrHistogramReduceUniforms {
  float currentHeadroom;
  float deltaTime;
  uint forceReset;
  uint _padding0;
};

struct HdrAdaptiveState {
  float breakpoint;
  float inferredPeak;
  float medianLog2;
  float p90Log2;
  float p99Log2;
  float brightCoverage;
  float currentHeadroom;
  uint valid;
};

// METALLUM scene color already contains physical scene-linear radiance. This
// state therefore controls exposure only; scenePeak is a measured percentile,
// never a reconstructed highlight target.
struct ActualHdrExposureState {
  float exposure;
  float scenePeak;
  float medianLog2;
  float p90Log2;
  float p99Log2;
  float brightCoverage;
  float currentHeadroom;
  uint valid;
};

float3 metallum_hdr_finite_or_zero(float3 value) {
  return select(float3(0.0), value, isfinite(value));
}
float3 metallum_hdr_finite_nonnegative(float3 value) {
  return max(metallum_hdr_finite_or_zero(value), 0.0);
}

vertex HdrVertexOut metallum_hdr_vs(uint vertexId [[vertex_id]]) {
  const float2 positions[3] = {
    float2(-1.0,  1.0),
    float2( 3.0,  1.0),
    float2(-1.0, -3.0)
  };
  const float2 uvs[3] = {
    float2(0.0,  1.0),
    float2(2.0,  1.0),
    float2(0.0, -1.0)
  };
  HdrVertexOut out;
  out.position = float4(positions[vertexId], 0.0, 1.0);
  out.uv = uvs[vertexId];
  return out;
}

float3 metallum_hdr_srgb_to_linear(float3 encoded, bool extendedRange) {
  encoded = metallum_hdr_finite_or_zero(encoded);
  float3 magnitude = extendedRange ? abs(encoded) : clamp(encoded, 0.0, 1.0);
  float3 low = magnitude / 12.92;
  float3 high = pow((magnitude + 0.055) / 1.055, float3(2.4));
  float3 decoded = select(high, low, magnitude <= float3(0.04045));
  return extendedRange ? copysign(decoded, encoded) : decoded;
}

float3 metallum_hdr_decode(float3 value, uint sourceEncoding) {
  value = metallum_hdr_finite_or_zero(value);
  if (sourceEncoding == 0u) {
    return metallum_hdr_srgb_to_linear(value, false);
  }
  if (sourceEncoding == 1u) {
    return max(metallum_hdr_srgb_to_linear(value, true), 0.0);
  }
  return max(value, 0.0);
}

float3 metallum_hdr_sdr_encoded_appearance(float3 value, uint sourceEncoding) {
  // SRGB and extended-SRGB scene values are already display encoded. A
  // linear source needs an explicit bounded transfer into the RGBA8 UI
  // target so the seeded backdrop represents the same SDR appearance.
  return sourceEncoding == 2u
    ? metallum_linear_to_srgb(metallum_fit_sdr_highlight(value))
    : clamp(value, 0.0, 1.0);
}

float3 metallum_hdr_quantize_unorm8(float3 value) {
  return floor(clamp(value, 0.0, 1.0) * 255.0 + 0.5) / 255.0;
}

float metallum_hdr_luminance(float3 color) {
  return dot(metallum_hdr_finite_nonnegative(color), float3(0.2126, 0.7152, 0.0722));
}

fragment float4 metallum_hdr_extract_fs(
  HdrVertexOut in [[stage_in]],
  texture2d<float> scene [[texture(0)]],
  texture2d<float> semantic [[texture(1)]],
  depth2d<float> sceneDepth [[texture(2)]],
  constant HdrExtractUniforms& uniforms [[buffer(0)]],
  device atomic_uint* histogram [[buffer(1)]]
) {
  uint2 origin = uint2(in.position.xy) * 4u;
  uint2 maximumCoordinate = max(uniforms.sourceSize, uint2(1u)) - 1u;
  float3 semanticBloomSum = float3(0.0);
  float averageY = 0.0;
  float semanticStrength = 0.0;

  for (uint yIndex = 0u; yIndex < 4u; ++yIndex) {
    for (uint xIndex = 0u; xIndex < 4u; ++xIndex) {
      uint2 coordinate = min(origin + uint2(xIndex, yIndex), maximumCoordinate);
      float4 encodedSample = scene.read(coordinate);
      float3 color = metallum_hdr_decode(encodedSample.rgb, uniforms.sourceEncoding);
      float y = metallum_hdr_luminance(color);
      averageY += y;

      if (uniforms.semanticAvailable != 0u) {
        uint4 semanticBytes = uint4(round(clamp(semantic.read(coordinate), 0.0, 1.0) * 255.0));
        uint code = semanticBytes.x;
        uint strengthCode = code & 127u;
        if (strengthCode != 0u) {
          uint markerPackedDepth = semanticBytes.y
            | (semanticBytes.z << 8u)
            | (semanticBytes.w << 16u);
          uint scenePackedDepth = uint(round(
            clamp(sceneDepth.read(coordinate), 0.0, 1.0) * 16777215.0
          ));
          // Minecraft 26.2 uses reversed-Z. A semantic fragment may be
          // nearer than the stored scene depth when translucent terrain
          // was rendered through an offscreen target, but it must not be
          // clearly behind a later opaque fragment.
          if (markerPackedDepth + 2u >= scenePackedDepth) {
            float candidateStrength = float(strengthCode) / 127.0;
            float candidateExact = (code & 128u) != 0u ? 1.0 : 0.0;
            float candidateBloomGain = candidateStrength
              * mix(0.20, 0.42, candidateExact);
            semanticBloomSum += max(color, 0.0) * candidateBloomGain;
            semanticStrength = max(semanticStrength, candidateStrength);
          }
        }
      }
    }
  }
  averageY *= 1.0 / 16.0;

  // Each quarter-resolution fragment contributes exactly one sample.
  // Source-authored semantic emitters are excluded so they do not teach
  // the generic scene reconstruction to boost themselves a second time.
  if (uniforms.histogramEnabled != 0u && semanticStrength <= 0.0) {
    float logY = clamp(log2(max(averageY, exp2(-12.0))), -12.0, 4.0);
    uint bin = min(uint((logY + 12.0) * 4.0), 63u);
    atomic_fetch_add_explicit(&histogram[bin], 1u, memory_order_relaxed);
  }

  if (uniforms.semanticAvailable != 0u) {
    return float4(
      semanticBloomSum * (1.0 / 16.0),
      averageY
    );
  }
  // Generic scene reconstruction now handles non-semantic highlights.
  // Keeping the old visual fallback would apply two unrelated heuristics
  // to the same pixel and create excessive halos.
  return float4(0.0, 0.0, 0.0, averageY);
}

fragment float4 metallum_actual_hdr_extract_fs(
  HdrVertexOut in [[stage_in]],
  texture2d<float> scene [[texture(0)]],
  constant HdrExtractUniforms& uniforms [[buffer(0)]],
  device atomic_uint* histogram [[buffer(1)]]
) {
  // The actual-radiance pass reads linear RGBA16Float. Once sanitized,
  // even 16 maximum finite values fit in the float accumulator.
  constexpr float3 luma(0.2126f, 0.7152f, 0.0722f);
  uint2 origin = uint2(in.position.xy) * 4u;
  uint2 maximumCoordinate = max(uniforms.sourceSize, uint2(1u)) - 1u;
  float3 bloomSum = float3(0.0);
  float averageY = 0.0;
  float3 peakBloom = float3(0.0);
  float peakLum = 0.0;

  for (uint yIndex = 0u; yIndex < 4u; ++yIndex) {
    for (uint xIndex = 0u; xIndex < 4u; ++xIndex) {
      uint2 coordinate = min(origin + uint2(xIndex, yIndex), maximumCoordinate);
      float3 radiance = metallum_hdr_finite_nonnegative(scene.read(coordinate).rgb);
      averageY += dot(radiance, luma);

      // Reference white is 1.0 in the material contract. Bloom is extracted
      // only from actual over-reference radiance, without semantic markers or
      // an inferred replacement for clipped SDR highlights.
      float3 overReference = max(radiance - 1.0, 0.0);
      float overLum = dot(overReference, luma);
      float bloomGate = smoothstep(0.0, 0.25, overLum);
      float3 candidateBloom = overReference * bloomGate;
      bloomSum += candidateBloom;
      if (overLum > peakLum) {
        peakLum = overLum;
        peakBloom = candidateBloom;
      }
    }
  }
  averageY *= 1.0 / 16.0;

  if (uniforms.histogramEnabled != 0u) {
    float logY = clamp(log2(max(averageY, exp2(-12.0))), -12.0, 4.0);
    uint bin = min(uint((logY + 12.0) * 4.0), 63u);
    atomic_fetch_add_explicit(&histogram[bin], 1u, memory_order_relaxed);
  }

  // Preserve isolated point-source energy: when a bright light occupies only
  // 1-2 texels in a 4x4 cell, a pure 1/16 arithmetic average dilutes its bloom
  // to near zero before blurring. For broad emitters, pointIsolation approaches 0.
  float3 avgBloom = bloomSum * (1.0 / 16.0);
  float pointIsolation = clamp(1.0 - (dot(avgBloom, luma) / max(peakLum, 1e-4)), 0.0, 1.0);
  float3 pointPreservedBloom = mix(avgBloom, peakBloom * 0.5, pointIsolation * 0.65);

  return float4(pointPreservedBloom, averageY);
}

kernel void metallum_hdr_histogram_build(
  texture2d<float, access::read> scene [[texture(0)]],
  texture2d<float, access::read> semantic [[texture(1)]],
  depth2d<float, access::read> sceneDepth [[texture(2)]],
  constant HdrExtractUniforms& uniforms [[buffer(0)]],
  device atomic_uint* histogram [[buffer(1)]],
  uint2 position [[thread_position_in_grid]]
) {
  uint2 quarterSize = (max(uniforms.sourceSize, uint2(1u)) + 3u) / 4u;
  if (any(position >= quarterSize)) {
    return;
  }
  uint2 origin = position * 4u;
  uint2 maximumCoordinate = max(uniforms.sourceSize, uint2(1u)) - 1u;
  float averageY = 0.0;
  float semanticStrength = 0.0;
  for (uint yIndex = 0u; yIndex < 4u; ++yIndex) {
    for (uint xIndex = 0u; xIndex < 4u; ++xIndex) {
      uint2 coordinate = min(origin + uint2(xIndex, yIndex), maximumCoordinate);
      float3 color = metallum_hdr_decode(scene.read(coordinate).rgb, uniforms.sourceEncoding);
      averageY += metallum_hdr_luminance(color);
      if (uniforms.semanticAvailable != 0u) {
        uint4 semanticBytes = uint4(round(clamp(semantic.read(coordinate), 0.0, 1.0) * 255.0));
        uint code = semanticBytes.x;
        uint strengthCode = code & 127u;
        if (strengthCode != 0u) {
          uint markerPackedDepth = semanticBytes.y
            | (semanticBytes.z << 8u)
            | (semanticBytes.w << 16u);
          uint scenePackedDepth = uint(round(
            clamp(sceneDepth.read(coordinate), 0.0, 1.0) * 16777215.0
          ));
          if (markerPackedDepth + 2u >= scenePackedDepth) {
            semanticStrength = max(semanticStrength, float(strengthCode) / 127.0);
          }
        }
      }
    }
  }
  averageY *= 1.0 / 16.0;
  if (semanticStrength <= 0.0) {
    float logY = clamp(log2(max(averageY, exp2(-12.0))), -12.0, 4.0);
    uint bin = min(uint((logY + 12.0) * 4.0), 63u);
    atomic_fetch_add_explicit(&histogram[bin], 1u, memory_order_relaxed);
  }
}

float metallum_hdr_temporal_scalar(float current, float target, float deltaTime) {
  float timeConstant = target > current ? 0.75 : 0.12;
  float blend = 1.0 - exp(-max(deltaTime, 0.0) / timeConstant);
  return mix(current, target, clamp(blend, 0.0, 1.0));
}

kernel void metallum_hdr_histogram_reduce(
  device atomic_uint* histogram [[buffer(0)]],
  device HdrAdaptiveState* stateBuffer [[buffer(1)]],
  constant HdrHistogramReduceUniforms& uniforms [[buffer(2)]],
  uint index [[thread_position_in_grid]]
) {
  if (index != 0u) {
    return;
  }

  uint bins[64];
  uint total = 0u;
  uint brightCount = 0u;
  for (uint bin = 0u; bin < 64u; ++bin) {
    uint count = atomic_exchange_explicit(&histogram[bin], 0u, memory_order_relaxed);
    bins[bin] = count;
    total += count;
    // Bin 46 starts at log2(Y)=-0.5 (Y~=0.707), a stable quantized
    // threshold for SDR highlights in this 0.25-stop histogram.
    if (bin >= 46u) {
      brightCount += count;
    }
  }

  HdrAdaptiveState previous = stateBuffer[0];
  float safeHeadroom = clamp(uniforms.currentHeadroom, 1.0, 8.0);
  float maximumInferredPeak = min(safeHeadroom, 3.0);
  if (total == 0u) {
    if (previous.valid == 0u) {
      previous.breakpoint = 0.70;
      previous.inferredPeak = 1.0;
    }
    previous.breakpoint = clamp(previous.breakpoint, 0.34, 0.70);
    previous.inferredPeak = clamp(previous.inferredPeak, 1.0, maximumInferredPeak);
    previous.currentHeadroom = safeHeadroom;
    stateBuffer[0] = previous;
    return;
  }

  uint rank50 = max(uint(ceil(float(total) * 0.50)), 1u);
  uint rank90 = max(uint(ceil(float(total) * 0.90)), 1u);
  uint rank99 = max(uint(ceil(float(total) * 0.99)), 1u);
  uint cumulative = 0u;
  uint bin50 = 63u;
  uint bin90 = 63u;
  uint bin99 = 63u;
  bool found50 = false;
  bool found90 = false;
  bool found99 = false;
  for (uint bin = 0u; bin < 64u; ++bin) {
    cumulative += bins[bin];
    if (!found50 && cumulative >= rank50) {
      bin50 = bin;
      found50 = true;
    }
    if (!found90 && cumulative >= rank90) {
      bin90 = bin;
      found90 = true;
    }
    if (!found99 && cumulative >= rank99) {
      bin99 = bin;
      found99 = true;
    }
  }

  float p50Log2 = -12.0 + (float(bin50) + 0.5) * 0.25;
  float p90Log2 = -12.0 + (float(bin90) + 0.5) * 0.25;
  float p99Log2 = -12.0 + (float(bin99) + 0.5) * 0.25;
  float p90Y = exp2(p90Log2);
  float p99Y = exp2(p99Log2);
  float brightCoverage = float(brightCount) / max(float(total), 1.0);

  float isolatedPresence = brightCount == 0u
    ? 0.0
    : 1.0 - smoothstep(0.02, 0.08, brightCoverage);
  float upperHighlightSignal = max(
    smoothstep(0.55, 1.0, p99Y),
    isolatedPresence
  );
  float broadHighlightSignal = smoothstep(0.24, 0.50, p90Y);
  float breakpointSignal = max(broadHighlightSignal, 0.5 * upperHighlightSignal);
  float targetBreakpoint = clamp(0.70 - 0.36 * breakpointSignal, 0.34, 0.70);

  // Sparse highlights can approach 92% of the inferred EDR range. Broad
  // outdoor light receives a larger fraction when headroom is scarce, so
  // sky and clouds visibly enter EDR at 1.2x without becoming multi-stop
  // emitters on a high-headroom display. Dense white remains restrained.
  float sparseWeight = 1.0 - smoothstep(0.08, 0.55, brightCoverage);
  float mappingHeadroom = min(safeHeadroom, 3.0);
  float lowHeadroomWeight = exp(-1.5 * max(mappingHeadroom - 1.0, 0.0));
  float denseFraction = mix(0.16, 0.35, lowHeadroomWeight);
  float broadSparseFraction = mix(0.20, 0.92, lowHeadroomWeight);
  float sparseExpansion = upperHighlightSignal
    * mix(denseFraction, 0.92, sparseWeight);
  float broadExpansion = broadHighlightSignal
    * mix(denseFraction, broadSparseFraction, sparseWeight);
  float expansionFraction = max(sparseExpansion, broadExpansion);
  float targetPeak = 1.0
    + (maximumInferredPeak - 1.0) * clamp(expansionFraction, 0.0, 0.92);
  targetPeak = min(targetPeak, maximumInferredPeak);

  bool reset = uniforms.forceReset != 0u
    || previous.valid == 0u
    || uniforms.deltaTime > 1.0
    || abs(p50Log2 - previous.medianLog2) > 2.0;
  float breakpoint = reset
    ? targetBreakpoint
    // A lower breakpoint means more HDR expansion, so invert it while
    // applying the same slow-rise / fast-fall response as inferredPeak.
    : -metallum_hdr_temporal_scalar(
        -previous.breakpoint,
        -targetBreakpoint,
        uniforms.deltaTime
      );
  float inferredPeak = reset
    ? targetPeak
    : metallum_hdr_temporal_scalar(previous.inferredPeak, targetPeak, uniforms.deltaTime);

  HdrAdaptiveState next;
  next.breakpoint = clamp(breakpoint, 0.34, 0.70);
  // This cap is deliberately immediate, independent of temporal fall, so
  // an EDR headroom drop can never leave an over-range frame in flight.
  next.inferredPeak = clamp(inferredPeak, 1.0, maximumInferredPeak);
  next.medianLog2 = p50Log2;
  next.p90Log2 = p90Log2;
  next.p99Log2 = p99Log2;
  next.brightCoverage = clamp(brightCoverage, 0.0, 1.0);
  next.currentHeadroom = safeHeadroom;
  next.valid = 1u;
  stateBuffer[0] = next;
}

kernel void metallum_actual_hdr_exposure_reduce(
  device atomic_uint* histogram [[buffer(0)]],
  device ActualHdrExposureState* stateBuffer [[buffer(1)]],
  constant HdrHistogramReduceUniforms& uniforms [[buffer(2)]],
  uint index [[thread_position_in_grid]]
) {
  if (index != 0u) {
    return;
  }

  uint bins[64];
  uint total = 0u;
  uint brightCount = 0u;
  for (uint bin = 0u; bin < 64u; ++bin) {
    uint count = atomic_exchange_explicit(&histogram[bin], 0u, memory_order_relaxed);
    bins[bin] = count;
    total += count;
    if (bin >= 48u) { // Y >= reference white.
      brightCount += count;
    }
  }

  ActualHdrExposureState previous = stateBuffer[0];
  float safeHeadroom = clamp(uniforms.currentHeadroom, 1.0, 8.0);
  if (total == 0u) {
    previous.exposure = previous.valid == 0u ? 1.0 : clamp(previous.exposure, 0.25, 1.0);
    previous.scenePeak = previous.valid == 0u ? 1.0 : max(previous.scenePeak, 0.0);
    previous.currentHeadroom = safeHeadroom;
    stateBuffer[0] = previous;
    return;
  }

  uint rank50 = max(uint(ceil(float(total) * 0.50)), 1u);
  uint rank90 = max(uint(ceil(float(total) * 0.90)), 1u);
  uint rank98 = max(uint(ceil(float(total) * 0.98)), 1u);
  uint rank99 = max(uint(ceil(float(total) * 0.99)), 1u);
  uint cumulative = 0u;
  uint bin50 = 63u;
  uint bin90 = 63u;
  uint bin98 = 63u;
  uint bin99 = 63u;
  bool found50 = false;
  bool found90 = false;
  bool found98 = false;
  bool found99 = false;
  for (uint bin = 0u; bin < 64u; ++bin) {
    cumulative += bins[bin];
    if (!found50 && cumulative >= rank50) {
      bin50 = bin;
      found50 = true;
    }
    if (!found90 && cumulative >= rank90) {
      bin90 = bin;
      found90 = true;
    }
    if (!found98 && cumulative >= rank98) {
      bin98 = bin;
      found98 = true;
    }
    if (!found99 && cumulative >= rank99) {
      bin99 = bin;
      found99 = true;
    }
  }

  float p50Log2 = -12.0 + (float(bin50) + 0.5) * 0.25;
  float p90Log2 = -12.0 + (float(bin90) + 0.5) * 0.25;
  float p98Log2 = -12.0 + (float(bin98) + 0.5) * 0.25;
  float p99Log2 = -12.0 + (float(bin99) + 0.5) * 0.25;
  float adaptationPeak = exp2(p98Log2);
  float measuredPeak = exp2(p99Log2);

  // The p98 control statistic is deliberately more robust than p99 to a small
  // torch/lava highlight crossing one histogram cell while the camera moves.
  // p99 remains the reported scene peak; the display shoulder independently
  // bounds sparse values that p98 excludes from global exposure.
  float targetExposure = min(
    1.0,
    max(0.25, (safeHeadroom * 0.92) / max(adaptationPeak, 1.0))
  );
  bool reset = uniforms.forceReset != 0u
    || previous.valid == 0u
    || !isfinite(previous.exposure)
    || !isfinite(previous.currentHeadroom);
  float exposure = targetExposure;
  if (!reset) {
    // Exposure is perceptual, so adapt in EV. A bounded time step prevents a
    // scheduler stall or pause from becoming a one-frame full-scene snap.
    float previousExposure = clamp(previous.exposure, 0.25, 1.0);
    float previousEv = log2(previousExposure);
    float targetEv = log2(targetExposure);
    float timeConstant = targetEv < previousEv ? 0.35 : 1.0;
    float deltaTime = clamp(uniforms.deltaTime, 0.0, 1.0 / 15.0);
    float blend = 1.0 - exp(-deltaTime / timeConstant);
    exposure = exp2(mix(previousEv, targetEv, clamp(blend, 0.0, 1.0)));

    // The output shoulder already enforces the current numeric headroom. Only
    // a meaningful hardware-headroom loss gets an immediate quality cap; a
    // small EDR readout wobble must not pulse the entire world.
    float headroomDeadband = max(0.05, 0.02 * max(previous.currentHeadroom, 1.0));
    bool meaningfulHeadroomDrop =
      safeHeadroom < previous.currentHeadroom - headroomDeadband;
    if (meaningfulHeadroomDrop) {
      exposure = min(exposure, targetExposure);
    }
  }

  ActualHdrExposureState next;
  next.exposure = clamp(exposure, 0.25, 1.0);
  next.scenePeak = measuredPeak;
  next.medianLog2 = p50Log2;
  next.p90Log2 = p90Log2;
  next.p99Log2 = p99Log2;
  next.brightCoverage = float(brightCount) / max(float(total), 1.0);
  next.currentHeadroom = safeHeadroom;
  next.valid = 1u;
  stateBuffer[0] = next;
}

struct ColorGradingAutoExposureUniforms {
  uint enabled;
  float minEv;
  float maxEv;
  float speed;
  float deltaTime;
  uint forceReset;
  uint _padding0;
  uint _padding1;
};

kernel void metallum_color_grading_auto_exposure_step(
  device const ActualHdrExposureState* hdrState [[buffer(0)]],
  device ColorGradingAutoExposureState* autoState [[buffer(1)]],
  constant ColorGradingAutoExposureUniforms& uniforms [[buffer(2)]],
  uint index [[thread_position_in_grid]]
) {
  if (index != 0u) {
    return;
  }
  if (uniforms.enabled == 0u) {
    autoState[0].smoothedEv = 0.0;
    autoState[0].valid = 0u;
    return;
  }
  ActualHdrExposureState meter = hdrState[0];
  if (meter.valid == 0u || !isfinite(meter.medianLog2) || !isfinite(meter.p90Log2)) {
    return;
  }
  float minEv = clamp(uniforms.minEv, -4.0, 2.0);
  float maxEv = clamp(max(uniforms.maxEv, minEv), -2.0, 4.0);
  // Target mid-gray key (0.18 -> log2(0.18) = -2.4739312) from median + subtle bright bias
  float sceneKeyLog2 = mix(meter.medianLog2, meter.p90Log2, 0.20);
  float targetEv = clamp(-2.4739312 - sceneKeyLog2, minEv, maxEv);

  ColorGradingAutoExposureState prev = autoState[0];
  bool reset = uniforms.forceReset != 0u
    || prev.valid == 0u
    || !isfinite(prev.smoothedEv)
    || uniforms.deltaTime > 1.0;
  float speed = clamp(uniforms.speed, 0.1, 10.0);
  float dt = clamp(uniforms.deltaTime, 0.0, 1.0 / 15.0);
  float blend = 1.0 - exp(-dt * speed);
  float nextEv = reset
    ? targetEv
    : mix(clamp(prev.smoothedEv, minEv, maxEv), targetEv, clamp(blend, 0.0, 1.0));

  ColorGradingAutoExposureState next;
  next.smoothedEv = isfinite(nextEv) ? clamp(nextEv, minEv, maxEv) : 0.0;
  next.lastKeyLog2 = sceneKeyLog2;
  next.valid = 1u;
  next._padding0 = 0u;
  autoState[0] = next;
}

// One compute dispatch keeps the source tile and horizontal FP16 intermediate
// in threadgroup memory. The separable aperture profile blends a Gaussian veil
// with a flatter, super-Gaussian core: block emitters keep a soft-square glow
// instead of expanding into a uniformly round cloud. A four-pixel halo lets
// the vertical stage finish without another texture or command encoder.
constant constexpr uint metallum_hdr_blur_tile_width = 16u;
constant constexpr uint metallum_hdr_blur_tile_height = 16u;
constant constexpr uint metallum_hdr_blur_radius = 4u;
constant constexpr uint metallum_hdr_blur_source_width =
  metallum_hdr_blur_tile_width + 2u * metallum_hdr_blur_radius;
constant constexpr uint metallum_hdr_blur_source_height =
  metallum_hdr_blur_tile_height + 2u * metallum_hdr_blur_radius;
constant constexpr uint metallum_hdr_blur_horizontal_rows =
  metallum_hdr_blur_tile_height + 2u * metallum_hdr_blur_radius;
constant constexpr uint metallum_hdr_blur_thread_width = 16u;
constant constexpr uint metallum_hdr_blur_thread_height = 16u;
constant constexpr float metallum_hdr_blur_weights[5] = {
  0.2133958287,
  0.1981377687,
  0.1393649061,
  0.0483211769,
  0.0074782339
};

kernel void metallum_hdr_blur(
  texture2d<float, access::read> source [[texture(0)]],
  texture2d<float, access::write> destination [[texture(1)]],
  threadgroup half4* sourceTile [[threadgroup(0)]],
  threadgroup half4* horizontalTile [[threadgroup(1)]],
  uint2 localPosition [[thread_position_in_threadgroup]],
  uint2 groupPosition [[threadgroup_position_in_grid]]
) {
  const uint lane = localPosition.y * metallum_hdr_blur_thread_width
    + localPosition.x;
  const uint laneCount = metallum_hdr_blur_thread_width
    * metallum_hdr_blur_thread_height;
  const uint sourceValueCount = metallum_hdr_blur_source_width
    * metallum_hdr_blur_source_height;
  const uint horizontalValueCount = metallum_hdr_blur_tile_width
    * metallum_hdr_blur_horizontal_rows;
  const int maximumX = int(source.get_width()) - 1;
  const int maximumY = int(source.get_height()) - 1;
  const int tileOriginX = int(groupPosition.x * metallum_hdr_blur_tile_width);
  const int tileOriginY = int(groupPosition.y * metallum_hdr_blur_tile_height);

  for (uint index = lane; index < sourceValueCount; index += laneCount) {
    const uint tileX = index % metallum_hdr_blur_source_width;
    const uint tileY = index / metallum_hdr_blur_source_width;
    const int sourceX = clamp(
      tileOriginX + int(tileX) - int(metallum_hdr_blur_radius),
      0,
      maximumX
    );
    const int sourceY = clamp(
      tileOriginY + int(tileY) - int(metallum_hdr_blur_radius),
      0,
      maximumY
    );
    sourceTile[index] = half4(source.read(uint2(sourceX, sourceY)));
  }

  threadgroup_barrier(mem_flags::mem_threadgroup);

  for (uint index = lane; index < horizontalValueCount; index += laneCount) {
    const uint localX = index % metallum_hdr_blur_tile_width;
    const uint haloY = index / metallum_hdr_blur_tile_width;
    const uint sourceCenter = haloY * metallum_hdr_blur_source_width
      + localX + metallum_hdr_blur_radius;
    float4 horizontal = float4(sourceTile[sourceCenter]) * metallum_hdr_blur_weights[0];
    for (uint offset = 1u; offset <= metallum_hdr_blur_radius; ++offset) {
      horizontal += float4(sourceTile[sourceCenter + offset])
        * metallum_hdr_blur_weights[offset];
      horizontal += float4(sourceTile[sourceCenter - offset])
        * metallum_hdr_blur_weights[offset];
    }
    // Match the old RGBA16Float intermediate instead of retaining extra
    // precision that would subtly change the established bloom image.
    horizontalTile[index] = half4(horizontal);
  }

  threadgroup_barrier(mem_flags::mem_threadgroup);

  const uint outputX = groupPosition.x * metallum_hdr_blur_tile_width
    + localPosition.x;
  const uint outputY = groupPosition.y * metallum_hdr_blur_tile_height
    + localPosition.y;
  if (outputX >= destination.get_width() || outputY >= destination.get_height()) {
    return;
  }
  const uint center = (localPosition.y + metallum_hdr_blur_radius)
    * metallum_hdr_blur_tile_width + localPosition.x;
  float4 vertical = float4(horizontalTile[center]) * metallum_hdr_blur_weights[0];
  for (uint offset = 1u; offset <= metallum_hdr_blur_radius; ++offset) {
    vertical += float4(horizontalTile[
      center + offset * metallum_hdr_blur_tile_width
    ]) * metallum_hdr_blur_weights[offset];
    vertical += float4(horizontalTile[
      center - offset * metallum_hdr_blur_tile_width
    ]) * metallum_hdr_blur_weights[offset];
  }
  destination.write(vertical, uint2(outputX, outputY));
}

fragment float4 metallum_hdr_ui_backdrop_fs(
  HdrVertexOut in [[stage_in]],
  texture2d<float> source [[texture(0)]],
  constant HdrUiBackdropUniforms& uniforms [[buffer(0)]]
) {
  constexpr sampler linearSampler(coord::normalized, address::clamp_to_edge, filter::linear);
  float3 sourceValue = source.sample(linearSampler, float2(in.uv.x, 1.0 - in.uv.y)).rgb;
  float3 encoded = metallum_hdr_sdr_encoded_appearance(
    sourceValue,
    uniforms.sourceEncoding
  );
  encoded = metallum_hdr_quantize_unorm8(encoded);
  return float4(encoded, 0.0);
}

fragment float4 metallum_hdr_ui_compare_fs(
  HdrVertexOut in [[stage_in]],
  texture2d<float> finalFrame [[texture(0)]],
  texture2d<float> sceneFrame [[texture(1)]],
  constant HdrUiCompareUniforms& uniforms [[buffer(0)]]
) {
  constexpr sampler smp(coord::normalized, address::clamp_to_edge, filter::linear);
  uint2 sourceSize = uint2(finalFrame.get_width(), finalFrame.get_height());
  uint2 maximumCoordinate = max(sourceSize, uint2(1u)) - 1u;
  uint2 origin = uint2(in.position.xy) * 2u;
  constexpr float residualTolerance = 1.1 / 255.0;
  float hardCoverage = 0.0;
  float dimmingCoverage = 0.0;
  for (uint yIndex = 0u; yIndex < 2u; ++yIndex) {
    for (uint xIndex = 0u; xIndex < 2u; ++xIndex) {
      uint2 coordinate = min(origin + uint2(xIndex, yIndex), maximumCoordinate);
      float4 finalValue = finalFrame.read(coordinate);
      if (uniforms.seededUiAvailable != 0u) {
        float alphaCoverage = clamp(finalValue.a, 0.0, 1.0);
        hardCoverage = max(hardCoverage, alphaCoverage);

        // The seeded target stores ordinary source-over coverage in alpha.
        // Alpha-zero GUI passes need their RGB operation classified:
        // multiplicative darkening (the vanilla vignette) attenuates the
        // HDR delta continuously, while invert/additive changes mask it.
        if (alphaCoverage == 0.0) {
          float2 sceneUv = (float2(coordinate) + 0.5) / float2(sourceSize);
          float3 sceneValue = uniforms.scaleScene != 0u
            ? sceneFrame.sample(smp, sceneUv).rgb
            : sceneFrame.read(coordinate).rgb;
          float3 expectedBackdrop = metallum_hdr_quantize_unorm8(
            metallum_hdr_sdr_encoded_appearance(
              sceneValue,
              uniforms.sourceEncoding
            )
          );
          float3 finalEncoded = clamp(finalValue.rgb, 0.0, 1.0);
          float3 delta = finalEncoded - expectedBackdrop;
          float difference = max(abs(delta.r), max(abs(delta.g), abs(delta.b)));
          if (difference > residualTolerance) {
            bool darkeningOnly = all(finalEncoded <= expectedBackdrop + residualTolerance);
            if (darkeningOnly) {
              float expectedY = metallum_hdr_luminance(
                metallum_hdr_srgb_to_linear(expectedBackdrop, false)
              );
              float finalY = metallum_hdr_luminance(
                metallum_hdr_srgb_to_linear(finalEncoded, false)
              );
              float transmission = expectedY > 1e-7
                ? clamp(finalY / expectedY, 0.0, 1.0)
                : 1.0;
              dimmingCoverage = max(dimmingCoverage, 1.0 - transmission);
            } else {
              hardCoverage = 1.0;
            }
          }
        }
      } else {
        float2 sceneUv = (float2(coordinate) + 0.5) / float2(sourceSize);
        float3 sceneValue = uniforms.scaleScene != 0u
          ? sceneFrame.sample(smp, sceneUv).rgb
          : sceneFrame.read(coordinate).rgb;
        float3 delta = abs(finalValue.rgb - sceneValue);
        float difference = max(delta.r, max(delta.g, delta.b));
        hardCoverage = max(
          hardCoverage,
          smoothstep(0.25 / 255.0, 0.75 / 255.0, difference)
        );
      }
    }
  }
  return float4(hardCoverage, dimmingCoverage, 0.0, 1.0);
}

fragment float4 metallum_hdr_ui_dilate_fs(
  HdrVertexOut in [[stage_in]],
  texture2d<float> source [[texture(0)]]
) {
  uint2 sourceSize = uint2(source.get_width(), source.get_height());
  int2 maximumCoordinate = int2(max(sourceSize, uint2(1u)) - 1u);
  int2 center = int2(in.position.xy);
  float2 centerControl = source.read(uint2(clamp(center, int2(0), maximumCoordinate))).rg;
  float hardCoverage = 0.0;
  for (int yOffset = -1; yOffset <= 1; ++yOffset) {
    for (int xOffset = -1; xOffset <= 1; ++xOffset) {
      uint2 coordinate = uint2(clamp(center + int2(xOffset, yOffset), int2(0), maximumCoordinate));
      hardCoverage = max(hardCoverage, source.read(coordinate).r);
    }
  }
  return float4(hardCoverage, centerControl.g, 0.0, 1.0);
}

// ---------------------------------------------------------------------------
// GOD-RAYS-1 / 1.1 Directional World-Space Visibility Volume Shaders
// ---------------------------------------------------------------------------

struct GodRayVisibilityUniforms {
  float4x4 inverseProjectionMatrix;
  float4x4 viewToWorldMatrix;
  float4x4 worldToViewMatrix;
  float4 cameraWorldPos;
  float4 froxelGridOrigin;
  float4 froxelCellSize;
  uint4 froxelGridDimensions;
  float nearPlane;
  float farPlane;
  float maxVolumetricDistance;
  float csmMaxDistance;
  uint sampleCount;
  uint lowResWidth;
  uint lowResHeight;
  uint debugMode;   // 0 = visibility, 1 = constant, 2 = depth, 3 = shaft_mask, 4 = overlay, 5 = grayscale, 6 = stability, 7 = froxel
  uint metricMode;  // 0 = lit_fraction, 1 = mean_visibility, 2 = shaft_mask
  uint samplingStrategy; // 0 = current_normalized, 1 = world_fixed_step, 2 = world_fixed_step_refined
  float fixedStepLength;
  float intensity;
  float sigmaScattering;
  float sigmaExtinction;
  float anisotropyG;
  float _padding0;
};

struct MetallumEnvironmentShadowV1 {
  float4x4 shadowFromView0;
  float4x4 shadowFromView1;
  float4x4 shadowFromView2;
  float4 directionAndFlags;
  float4 directionalRadiance;
  float4 skyIrradiance;
  float4 ambientRadiance;
  float4 cascadeSplits;
  float4 texelAndBias;
  float4 cascadeBlend;
  uint4 contract;
  float4 worldUpAndMedium;
  float4 cascadeNormalBias;
  float4 materialWeatherAndTime;
  uint4 materialContract;
  float4 cloudOffsetAndGridSize;
  float4 cloudParams;
  float4 cloudShadowFadeAndStrength;
  uint4 cloudContract;
  float4 skyReflectionColorAndHorizonStrength;
  float4 horizonReflectionColorAndCloudFogEnd;
  float4 waterStillSpriteUv;
  float4 waterFlowSpriteUv;
  float4 styleWaterOptics0;
  float4 styleWaterOptics1;
  float4 styleWaterOptics2;
  float4 styleWaterAbsorption;
  float4 styleLightingAndSss;
  float4 styleBlocklightAndGi;
  float4 styleSurfaceAndWave;
  float4 styleWaterTimingExt;
};

static inline float evaluateVisibilityAtPoint(
  float3 posView,
  constant GodRayVisibilityUniforms& uniforms,
  constant MetallumEnvironmentShadowV1& env,
  depth2d<float> shadowCascade0,
  sampler shadowSampler0,
  depth2d<float> shadowCascade1,
  sampler shadowSampler1,
  depth2d<float> shadowCascade2,
  sampler shadowSampler2
) {
  // If shadows are disabled in environment, return 0
  if ((env.contract.w & 1u) == 0u || env.directionAndFlags.w < 0.5) {
    return 0.0;
  }

  uint cascadeCount = clamp(env.contract.y, 1u, 3u);
  float dist = length(posView);

  // Test Cascade 0 (nearest, highest resolution)
  if (dist <= env.cascadeSplits.x) {
    float4 clip0 = env.shadowFromView0 * float4(posView, 1.0);
    if (abs(clip0.w) > 1.0e-6 && isfinite(clip0.x) && isfinite(clip0.y) && isfinite(clip0.z)) {
      float3 ndc0 = clip0.xyz / clip0.w;
      float2 uv0 = ndc0.xy * 0.5 + 0.5;
      if (uv0.x >= 0.001 && uv0.x <= 0.999 && uv0.y >= 0.001 && uv0.y <= 0.999 && ndc0.z >= 0.0 && ndc0.z <= 1.0) {
        float shadowDepth = clamp(ndc0.z + max(env.texelAndBias.y, 0.0001), 0.0, 1.0);
        return shadowCascade0.sample_compare(shadowSampler0, uv0, shadowDepth);
      }
    }
  }

  // Test Cascade 1
  if (dist <= env.cascadeSplits.y && cascadeCount > 1u) {
    float4 clip1 = env.shadowFromView1 * float4(posView, 1.0);
    if (abs(clip1.w) > 1.0e-6 && isfinite(clip1.x) && isfinite(clip1.y) && isfinite(clip1.z)) {
      float3 ndc1 = clip1.xyz / clip1.w;
      float2 uv1 = ndc1.xy * 0.5 + 0.5;
      if (uv1.x >= 0.001 && uv1.x <= 0.999 && uv1.y >= 0.001 && uv1.y <= 0.999 && ndc1.z >= 0.0 && ndc1.z <= 1.0) {
        float shadowDepth = clamp(ndc1.z + max(env.texelAndBias.y, 0.0001), 0.0, 1.0);
        return shadowCascade1.sample_compare(shadowSampler1, uv1, shadowDepth);
      }
    }
  }

  // Test Cascade 2
  if (dist <= env.cascadeSplits.z && cascadeCount > 2u) {
    float4 clip2 = env.shadowFromView2 * float4(posView, 1.0);
    if (abs(clip2.w) > 1.0e-6 && isfinite(clip2.x) && isfinite(clip2.y) && isfinite(clip2.z)) {
      float3 ndc2 = clip2.xyz / clip2.w;
      float2 uv2 = ndc2.xy * 0.5 + 0.5;
      if (uv2.x >= 0.001 && uv2.x <= 0.999 && uv2.y >= 0.001 && uv2.y <= 0.999 && ndc2.z >= 0.0 && ndc2.z <= 1.0) {
        float shadowDepth = clamp(ndc2.z + max(env.texelAndBias.y, 0.0001), 0.0, 1.0);
        return shadowCascade2.sample_compare(shadowSampler2, uv2, shadowDepth);
      }
    }
  }

  return 0.0;
}

static inline float3 godRayFalseColor(float v) {
  v = clamp(v, 0.0, 1.0);
  if (v < 0.25) {
    float t = v / 0.25;
    return mix(float3(1.0, 0.0, 0.0), float3(1.0, 1.0, 0.0), t); // Red to Yellow
  } else if (v < 0.5) {
    float t = (v - 0.25) / 0.25;
    return mix(float3(1.0, 1.0, 0.0), float3(0.0, 1.0, 0.0), t); // Yellow to Green
  } else if (v < 0.75) {
    float t = (v - 0.5) / 0.25;
    return mix(float3(0.0, 1.0, 0.0), float3(0.0, 1.0, 1.0), t); // Green to Cyan
  } else {
    float t = (v - 0.75) / 0.25;
    return mix(float3(0.0, 1.0, 1.0), float3(0.0, 0.0, 1.0), t); // Cyan to Blue
  }
}

fragment float4 metallum_god_ray_visibility_fs(
  HdrVertexOut in [[stage_in]],
  depth2d<float> sceneDepth [[texture(0)]],
  depth2d<float> shadowCascade0 [[texture(13)]],
  depth2d<float> shadowCascade1 [[texture(14)]],
  depth2d<float> shadowCascade2 [[texture(15)]],
  sampler shadowSampler0 [[sampler(13)]],
  sampler shadowSampler1 [[sampler(14)]],
  sampler shadowSampler2 [[sampler(15)]],
  constant GodRayVisibilityUniforms& uniforms [[buffer(0)]],
  constant MetallumEnvironmentShadowV1& env [[buffer(26)]]
) {
  uint2 sceneDepthSize = uint2(sceneDepth.get_width(), sceneDepth.get_height());
  float2 texUv = float2(in.uv.x, 1.0 - in.uv.y);
  uint2 depthCoord = min(uint2(texUv * float2(sceneDepthSize)), max(sceneDepthSize, uint2(1u)) - 1u);
  float rawDepth = sceneDepth.read(depthCoord);

  float ndcX = in.uv.x * 2.0 - 1.0;
  float ndcY = in.uv.y * 2.0 - 1.0;

  float4 nearClip = float4(ndcX, ndcY, 1.0, 1.0);
  float4 nearViewH = uniforms.inverseProjectionMatrix * nearClip;
  float3 nearView = nearViewH.xyz / max(nearViewH.w, 1.0e-7);
  float3 rayDir = normalize(nearView);

  float tStart = max(uniforms.nearPlane, 0.05);
  float tEnd;
  if (rawDepth > 0.0) {
    float4 sceneClip = float4(ndcX, ndcY, rawDepth, 1.0);
    float4 sceneViewH = uniforms.inverseProjectionMatrix * sceneClip;
    float3 sceneView = sceneViewH.xyz / max(sceneViewH.w, 1.0e-7);
    float tScene = length(sceneView);
    tEnd = min(tScene, uniforms.maxVolumetricDistance);
  } else {
    tEnd = min(uniforms.maxVolumetricDistance, uniforms.csmMaxDistance);
  }

  if (tEnd <= tStart) {
    return float4(0.0, 0.0, 0.0, 1.0);
  }

  // Strategy 0: CURRENT_NORMALIZED
  if (uniforms.samplingStrategy == 0u) {
    uint sampleCount = max(uniforms.sampleCount, 1u);
    float totalVis = 0.0;
    float maxVis = 0.0;
    float minVis = 1.0;
    uint litCount = 0u;
    float invN = 1.0 / float(sampleCount);

    for (uint i = 0u; i < sampleCount; ++i) {
      float u = (float(i) + 0.5) * invN;
      float t = mix(tStart, tEnd, u);
      float3 posView = rayDir * t;
      float vis = evaluateVisibilityAtPoint(posView, uniforms, env, shadowCascade0, shadowSampler0, shadowCascade1, shadowSampler1, shadowCascade2, shadowSampler2);

      totalVis += vis;
      maxVis = max(maxVis, vis);
      minVis = min(minVis, vis);
      if (vis >= 0.5) {
        litCount++;
      }
    }

    float meanVis = clamp(totalVis * invN, 0.0, 1.0);
    float litFraction = clamp(float(litCount) * invN, 0.0, 1.0);
    bool hasLit = maxVis >= 0.5;
    bool hasShadow = minVis < 0.5;
    float shaftMask = (hasLit && hasShadow) ? litFraction : 0.0;

    float outputValue;
    if (uniforms.debugMode == 6u || uniforms.metricMode == 1u) {
      outputValue = meanVis;
    } else if (uniforms.metricMode == 2u || uniforms.debugMode == 3u) {
      outputValue = shaftMask;
    } else {
      outputValue = litFraction;
    }
    return float4(outputValue, 0.0, 0.0, 1.0);
  }

  // Common World-Ray setup for Strategy 1 and 2
  float4 rayDirWorld4 = uniforms.viewToWorldMatrix * float4(rayDir, 0.0);
  float3 rayDirWorld = normalize(rayDirWorld4.xyz);
  float s0 = dot(uniforms.cameraWorldPos.xyz, rayDirWorld);
  float deltaS = max(uniforms.fixedStepLength, 0.05);

  float kFirst = ceil((s0 + tStart) / deltaS);
  float tFirst = kFirst * deltaS - s0;
  if (tFirst < tStart) {
    tFirst += deltaS;
  }

  // Strategy 1: WORLD_FIXED_STEP
  if (uniforms.samplingStrategy == 1u) {
    uint maxSteps = min(uniforms.sampleCount, 128u);
    float totalVis = 0.0;
    float maxVis = 0.0;
    float minVis = 1.0;
    uint stepCount = 0u;
    uint litCount = 0u;

    for (uint i = 0u; i < maxSteps; ++i) {
      float t = tFirst + float(i) * deltaS;
      if (t > tEnd) {
        break;
      }
      float3 posView = rayDir * t;
      float vis = evaluateVisibilityAtPoint(posView, uniforms, env, shadowCascade0, shadowSampler0, shadowCascade1, shadowSampler1, shadowCascade2, shadowSampler2);

      totalVis += vis;
      maxVis = max(maxVis, vis);
      minVis = min(minVis, vis);
      if (vis >= 0.5) {
        litCount++;
      }
      stepCount++;
    }

    if (stepCount == 0u) {
      return float4(0.0, 0.0, 0.0, 1.0);
    }
    float invSteps = 1.0 / float(stepCount);
    float meanVis = clamp(totalVis * invSteps, 0.0, 1.0);
    float litFraction = clamp(float(litCount) * invSteps, 0.0, 1.0);
    bool hasLit = maxVis >= 0.5;
    bool hasShadow = minVis < 0.5;
    float shaftMask = (hasLit && hasShadow) ? litFraction : 0.0;

    float outputValue;
    if (uniforms.debugMode == 6u || uniforms.metricMode == 1u) {
      outputValue = meanVis;
    } else if (uniforms.metricMode == 2u || uniforms.debugMode == 3u) {
      outputValue = shaftMask;
    } else {
      outputValue = litFraction;
    }
    return float4(outputValue, 0.0, 0.0, 1.0);
  }

  // Strategy 2: WORLD_FIXED_STEP_REFINED (Continuous Lit-Length Integration + 3-step transition search)
  uint maxSteps = min(uniforms.sampleCount, 128u);
  float totalRayLength = max(tEnd - tStart, 1.0e-5);
  float litLength = 0.0;
  float maxVis = 0.0;
  float minVis = 1.0;

  float tPrev = tStart;
  float3 posViewPrev = rayDir * tPrev;
  float visPrev = evaluateVisibilityAtPoint(posViewPrev, uniforms, env, shadowCascade0, shadowSampler0, shadowCascade1, shadowSampler1, shadowCascade2, shadowSampler2);
  maxVis = max(maxVis, visPrev);
  minVis = min(minVis, visPrev);

  for (uint i = 0u; i <= maxSteps; ++i) {
    float tCurr = (i == 0u) ? tFirst : (tFirst + float(i) * deltaS);
    if (tCurr <= tPrev) {
      continue;
    }
    if (tCurr > tEnd) {
      tCurr = tEnd;
    }
    float intervalLength = tCurr - tPrev;
    if (intervalLength <= 1.0e-5) {
      if (tCurr >= tEnd) break;
      continue;
    }

    float3 posViewCurr = rayDir * tCurr;
    float visCurr = evaluateVisibilityAtPoint(posViewCurr, uniforms, env, shadowCascade0, shadowSampler0, shadowCascade1, shadowSampler1, shadowCascade2, shadowSampler2);
    maxVis = max(maxVis, visCurr);
    minVis = min(minVis, visCurr);

    bool prevLit = visPrev >= 0.5;
    bool currLit = visCurr >= 0.5;

    if (prevLit && currLit) {
      litLength += intervalLength;
    } else if (!prevLit && !currLit) {
      // Both endpoints shadowed: probe midpoint to preserve narrow 0.5-block apertures
      float tMid = 0.5 * (tPrev + tCurr);
      float3 posViewMid = rayDir * tMid;
      float visMid = evaluateVisibilityAtPoint(posViewMid, uniforms, env, shadowCascade0, shadowSampler0, shadowCascade1, shadowSampler1, shadowCascade2, shadowSampler2);
      maxVis = max(maxVis, visMid);
      minVis = min(minVis, visMid);
      if (visMid >= 0.5) {
        // Thin lit shaft between two shadow endpoints: 3-step refine both boundaries
        float a1 = tPrev, b1 = tMid;
        for (uint r = 0u; r < 3u; ++r) {
          float m = 0.5 * (a1 + b1);
          float vm = evaluateVisibilityAtPoint(rayDir * m, uniforms, env, shadowCascade0, shadowSampler0, shadowCascade1, shadowSampler1, shadowCascade2, shadowSampler2);
          if (vm < 0.5) a1 = m; else b1 = m;
        }
        float tEnter = 0.5 * (a1 + b1);

        float a2 = tMid, b2 = tCurr;
        for (uint r = 0u; r < 3u; ++r) {
          float m = 0.5 * (a2 + b2);
          float vm = evaluateVisibilityAtPoint(rayDir * m, uniforms, env, shadowCascade0, shadowSampler0, shadowCascade1, shadowSampler1, shadowCascade2, shadowSampler2);
          if (vm >= 0.5) a2 = m; else b2 = m;
        }
        float tExit = 0.5 * (a2 + b2);
        litLength += max(tExit - tEnter, 0.0);
      }
    } else {
      // Transition interval: 3-step binary search to find transition boundary
      float a = tPrev;
      float b = tCurr;
      for (uint r = 0u; r < 3u; ++r) {
        float m = 0.5 * (a + b);
        float vm = evaluateVisibilityAtPoint(rayDir * m, uniforms, env, shadowCascade0, shadowSampler0, shadowCascade1, shadowSampler1, shadowCascade2, shadowSampler2);
        if ((vm >= 0.5) == prevLit) {
          a = m;
        } else {
          b = m;
        }
      }
      float tTrans = 0.5 * (a + b);
      if (prevLit) {
        litLength += max(tTrans - tPrev, 0.0);
      } else {
        litLength += max(tCurr - tTrans, 0.0);
      }
    }

    tPrev = tCurr;
    visPrev = visCurr;
    if (tCurr >= tEnd) {
      break;
    }
  }

  float continuousVisibility = clamp(litLength / totalRayLength, 0.0, 1.0);
  bool hasLit = maxVis >= 0.5;
  bool hasShadow = minVis < 0.5;
  float shaftMask = (hasLit && hasShadow) ? continuousVisibility : 0.0;

  float outputValue;
  if (uniforms.metricMode == 2u || uniforms.debugMode == 3u) {
    outputValue = shaftMask;
  } else {
    outputValue = continuousVisibility;
  }
  return float4(outputValue, 0.0, 0.0, 1.0);
}

// Henyey-Greenstein anisotropic single-scattering phase function with isotropic base
static inline float henyeyGreensteinPhase(float cosTheta, float g) {
  float g2 = g * g;
  float denom = 1.0 + g2 - 2.0 * g * cosTheta;
  denom = max(denom, 1.0e-4);
  float hg = (1.0 / (4.0 * M_PI_F)) * ((1.0 - g2) / (denom * sqrt(denom)));
  float iso = 1.0 / (4.0 * M_PI_F);
  return mix(iso, hg, 0.7);
}

// Trilinearly samples the 64x36x32 world froxel volume stored in a 512x144 atlas
static inline float sampleFroxelAtlas(
  float3 worldPos,
  texture2d<float> froxelAtlas,
  constant GodRayVisibilityUniforms& uniforms
) {
  constexpr sampler smpLinear(coord::normalized, address::clamp_to_edge, filter::linear);

  // Continuous voxel coordinate within grid
  float3 relPos = (worldPos - uniforms.froxelGridOrigin.xyz) / max(uniforms.froxelCellSize.xyz, float3(0.01));
  float3 v = relPos - 0.5;

  float maxVx = float(uniforms.froxelGridDimensions.x) - 1.0;
  float maxVy = float(uniforms.froxelGridDimensions.y) - 1.0;
  float maxVz = float(uniforms.froxelGridDimensions.z) - 1.0;

  if (v.x < -0.5 || v.x > maxVx + 0.5
      || v.y < -0.5 || v.y > maxVy + 0.5
      || v.z < -0.5 || v.z > maxVz + 0.5) {
    return 0.0;
  }

  float vzClamped = clamp(v.z, 0.0, maxVz);
  uint k0 = uint(floor(vzClamped));
  uint k1 = min(k0 + 1u, uint(maxVz));
  float fz = vzClamped - float(k0);

  float vxClamped = clamp(v.x, 0.0, maxVx);
  float vyClamped = clamp(v.y, 0.0, maxVy);

  // Clamp sub-texel UV to tile interior [0.5, size - 0.5] to prevent bleeding into adjacent slices
  float tileU = clamp(vxClamped + 0.5, 0.5, 63.5);
  float tileV = clamp(vyClamped + 0.5, 0.5, 35.5);

  // Slice k0 UV in 512x144 atlas
  uint tileX0 = k0 % 8u;
  uint tileY0 = k0 / 8u;
  float2 uv0 = float2(
    (float(tileX0 * 64u) + tileU) / 512.0,
    (float(tileY0 * 36u) + tileV) / 144.0
  );

  // Slice k1 UV in 512x144 atlas
  uint tileX1 = k1 % 8u;
  uint tileY1 = k1 / 8u;
  float2 uv1 = float2(
    (float(tileX1 * 64u) + tileU) / 512.0,
    (float(tileY1 * 36u) + tileV) / 144.0
  );

  float s0 = froxelAtlas.sample(smpLinear, uv0).r;
  float s1 = froxelAtlas.sample(smpLinear, uv1).r;

  return mix(s0, s1, fz);
}

fragment float4 metallum_god_ray_visualize_fs(
  HdrVertexOut in [[stage_in]],
  texture2d<float> visibilityTexture [[texture(0)]],
  depth2d<float> sceneDepth [[texture(1)]],
  constant GodRayVisibilityUniforms& uniforms [[buffer(0)]],
  constant MetallumEnvironmentShadowV1& env [[buffer(26)]]
) {
  constexpr sampler smp(coord::normalized, address::clamp_to_edge, filter::linear);
  // Mode 1: CONSTANT (Full-screen Magenta to guarantee debug presentation path)
  if (uniforms.debugMode == 1u) {
    return float4(1.0, 0.0, 1.0, 1.0);
  }

  // Mode 2: DEPTH (Visualize scene depth aligned to world geometry)
  if (uniforms.debugMode == 2u) {
    uint2 depthSize = uint2(sceneDepth.get_width(), sceneDepth.get_height());
    float2 texUv = float2(in.uv.x, 1.0 - in.uv.y);
    uint2 depthCoord = min(uint2(texUv * float2(depthSize)), max(depthSize, uint2(1u)) - 1u);
    float rawDepth = sceneDepth.read(depthCoord);
    if (rawDepth <= 0.0) {
      // Clear/Sky: Dark Navy Blue
      return float4(0.05, 0.05, 0.25, 1.0);
    }
    float ndcX = in.uv.x * 2.0 - 1.0;
    float ndcY = in.uv.y * 2.0 - 1.0;
    float4 clip = float4(ndcX, ndcY, rawDepth, 1.0);
    float4 viewH = uniforms.inverseProjectionMatrix * clip;
    float3 view = viewH.xyz / max(viewH.w, 1.0e-7);
    float dist = length(view);
    float norm = clamp(dist / 48.0, 0.0, 1.0);
    float g = 1.0 - norm;
    return float4(g, g, g, 1.0);
  }

  // Mode 7: FROXEL / Mode 10: FREEZE_PHYSICAL_CAMERA (Sample 3D World-Space Froxel Volume)
  if (uniforms.debugMode == 7u || uniforms.debugMode == 10u) {
    uint2 depthCoord = min(uint2(in.position.xy), uint2(sceneDepth.get_width() - 1u, sceneDepth.get_height() - 1u));
    float rawDepth = sceneDepth.read(depthCoord);

    float viewW = max(float(sceneDepth.get_width()), 1.0);
    float viewH = max(float(sceneDepth.get_height()), 1.0);
    float ndcX = (in.position.x + 0.5) / viewW * 2.0 - 1.0;
    float ndcY = 1.0 - (in.position.y + 0.5) / viewH * 2.0;

    float4 clipNear = float4(ndcX, ndcY, 0.0, 1.0);
    float4 viewNearH = uniforms.inverseProjectionMatrix * clipNear;
    float3 viewNear = viewNearH.xyz / max(abs(viewNearH.w), 1.0e-7);

    float4 clipFar = float4(ndcX, ndcY, 1.0, 1.0);
    float4 viewFarH = uniforms.inverseProjectionMatrix * clipFar;
    float3 viewFar = viewFarH.xyz / max(abs(viewFarH.w), 1.0e-7);

    float3 rayDirView = normalize(viewFar - viewNear);
    float4 rayDirWorld4 = uniforms.viewToWorldMatrix * float4(rayDirView, 0.0);
    float3 rayDirWorld = normalize(rayDirWorld4.xyz);

    float tStart = max(uniforms.nearPlane, 0.05);
    float tEnd = min(uniforms.maxVolumetricDistance, uniforms.csmMaxDistance);
    if (rawDepth > 0.0001 && rawDepth < 0.9999) {
      float sceneNdcZ = rawDepth * 2.0 - 1.0;
      float4 sceneClip = float4(ndcX, ndcY, sceneNdcZ, 1.0);
      float4 sceneViewH = uniforms.inverseProjectionMatrix * sceneClip;
      if (abs(sceneViewH.w) > 1.0e-6) {
        float3 sceneView = sceneViewH.xyz / sceneViewH.w;
        tEnd = min(length(sceneView), uniforms.maxVolumetricDistance);
      }
    }

    float deltaS = max(uniforms.froxelCellSize.x * 0.5, 0.2);
    float s0 = dot(uniforms.cameraWorldPos.xyz, rayDirWorld);
    float kFirst = ceil((s0 + tStart) / deltaS);
    float tFirst = kFirst * deltaS - s0;
    if (tFirst < tStart) {
      tFirst += deltaS;
    }

    float accumulatedLit = 0.0;
    uint maxSteps = 96u;

    for (uint s = 0u; s < maxSteps; ++s) {
      float t = tFirst + float(s) * deltaS;
      if (t > tEnd) {
        break;
      }
      float3 worldPos = uniforms.cameraWorldPos.xyz + rayDirWorld * t;
      float vis = sampleFroxelAtlas(worldPos, visibilityTexture, uniforms);
      accumulatedLit += vis * deltaS;
    }

    float rayLength = max(tEnd - tStart, 0.05);
    float vNorm = clamp(accumulatedLit / rayLength, 0.0, 1.0);
    float vExp = clamp(1.0 - exp(-accumulatedLit * 0.15), 0.0, 1.0);

    float v;
    if (uniforms.metricMode == 0u || uniforms.metricMode == 1u) {
      // Normalized ray visibility: strictly invariant to eye altitude & jumping
      v = vNorm;
    } else {
      v = vExp;
    }
    return float4(v, v, v, 1.0);
  }

  // Mode 8: WORLD_GRID_DEBUG (Visualize 3D world-space froxel grid borders)
  if (uniforms.debugMode == 8u) {
    uint2 depthCoord = min(uint2(in.position.xy), uint2(sceneDepth.get_width() - 1u, sceneDepth.get_height() - 1u));
    float rawDepth = sceneDepth.read(depthCoord);

    float viewW = max(float(sceneDepth.get_width()), 1.0);
    float viewH = max(float(sceneDepth.get_height()), 1.0);
    float ndcX = (in.position.x + 0.5) / viewW * 2.0 - 1.0;
    float ndcY = 1.0 - (in.position.y + 0.5) / viewH * 2.0;

    float4 clipNear = float4(ndcX, ndcY, 0.0, 1.0);
    float4 viewNearH = uniforms.inverseProjectionMatrix * clipNear;
    float3 viewNear = viewNearH.xyz / max(abs(viewNearH.w), 1.0e-7);

    float4 clipFar = float4(ndcX, ndcY, 1.0, 1.0);
    float4 viewFarH = uniforms.inverseProjectionMatrix * clipFar;
    float3 viewFar = viewFarH.xyz / max(abs(viewFarH.w), 1.0e-7);

    float3 rayDirView = normalize(viewFar - viewNear);
    float4 rayDirWorld4 = uniforms.viewToWorldMatrix * float4(rayDirView, 0.0);
    float3 rayDirWorld = normalize(rayDirWorld4.xyz);

    float tStart = max(uniforms.nearPlane, 0.05);
    float tEnd = min(uniforms.maxVolumetricDistance, uniforms.csmMaxDistance);
    if (rawDepth > 0.0001 && rawDepth < 0.9999) {
      float sceneNdcZ = rawDepth * 2.0 - 1.0;
      float4 sceneClip = float4(ndcX, ndcY, sceneNdcZ, 1.0);
      float4 sceneViewH = uniforms.inverseProjectionMatrix * sceneClip;
      if (abs(sceneViewH.w) > 1.0e-6) {
        float3 sceneView = sceneViewH.xyz / sceneViewH.w;
        tEnd = min(length(sceneView), uniforms.maxVolumetricDistance);
      }
    }

    float deltaS = max(uniforms.froxelCellSize.x * 0.5, 0.2);
    float s0 = dot(uniforms.cameraWorldPos.xyz, rayDirWorld);
    float kFirst = ceil((s0 + tStart) / deltaS);
    float tFirst = kFirst * deltaS - s0;
    if (tFirst < tStart) {
      tFirst += deltaS;
    }

    float gridAccum = 0.0;
    uint maxSteps = 96u;

    for (uint s = 0u; s < maxSteps; ++s) {
      float t = tFirst + float(s) * deltaS;
      if (t > tEnd) break;
      float3 worldPos = uniforms.cameraWorldPos.xyz + rayDirWorld * t;
      float3 cellFract = abs(fract(worldPos / max(uniforms.froxelCellSize.x, 0.01)) - 0.5);
      float edgeDist = 0.5 - max(cellFract.x, max(cellFract.y, cellFract.z));
      if (edgeDist < 0.06) {
        gridAccum += 0.2;
      }
    }

    float sceneTone = (rawDepth > 0.0001 && rawDepth < 0.9999) ? 0.2 : 0.05;
    float3 col = mix(float3(sceneTone), float3(0.0, 1.0, 0.4), clamp(gridAccum, 0.0, 1.0));
    return float4(col, 1.0);
  }

  // Mode 9: CAMERA_MATRIX_DEBUG (Visualize world coordinates and ray directions)
  if (uniforms.debugMode == 9u) {
    uint2 depthCoord = min(uint2(in.position.xy), uint2(sceneDepth.get_width() - 1u, sceneDepth.get_height() - 1u));
    float rawDepth = sceneDepth.read(depthCoord);

    float viewW = max(float(sceneDepth.get_width()), 1.0);
    float viewH = max(float(sceneDepth.get_height()), 1.0);
    float ndcX = (in.position.x + 0.5) / viewW * 2.0 - 1.0;
    float ndcY = 1.0 - (in.position.y + 0.5) / viewH * 2.0;
    if (rawDepth > 0.0001 && rawDepth < 0.9999) {
      float sceneNdcZ = rawDepth * 2.0 - 1.0;
      float4 sceneClip = float4(ndcX, ndcY, sceneNdcZ, 1.0);
      float4 sceneViewH = uniforms.inverseProjectionMatrix * sceneClip;
      if (abs(sceneViewH.w) > 1.0e-6) {
        float3 sceneView = sceneViewH.xyz / sceneViewH.w;
        float4 sceneWorldRel4 = uniforms.viewToWorldMatrix * float4(sceneView, 0.0);
        float3 worldHit = uniforms.cameraWorldPos.xyz + sceneWorldRel4.xyz;
        // Fractional world coordinates mod 1.0 shows fixed 1-block lattice on surfaces
        float3 worldFract = abs(fract(worldHit) - 0.5) * 2.0;
        return float4(worldFract, 1.0);
      }
    }
    float4 clipFar = float4(ndcX, ndcY, 1.0, 1.0);
    float4 viewFarH = uniforms.inverseProjectionMatrix * clipFar;
    float3 viewFar = viewFarH.xyz / max(abs(viewFarH.w), 1.0e-7);
    float4 rayDirWorld4 = uniforms.viewToWorldMatrix * float4(normalize(viewFar), 0.0);
    float3 rayDirWorld = normalize(rayDirWorld4.xyz);
    return float4(rayDirWorld * 0.5 + 0.5, 1.0);
  }

  // Mode 12: CAMERA_DELTA_DEBUG (Visualize camera altitude, froxel grid origin snap, and world hit point)
  if (uniforms.debugMode == 12u) {
    uint2 depthCoord = min(uint2(in.position.xy), uint2(sceneDepth.get_width() - 1u, sceneDepth.get_height() - 1u));
    float rawDepth = sceneDepth.read(depthCoord);

    float viewW = max(float(sceneDepth.get_width()), 1.0);
    float viewH = max(float(sceneDepth.get_height()), 1.0);
    float ndcX = (in.position.x + 0.5) / viewW * 2.0 - 1.0;
    float ndcY = 1.0 - (in.position.y + 0.5) / viewH * 2.0;

    float rCam = abs(fract(uniforms.cameraWorldPos.y) - 0.5) * 2.0; // Red: Camera vertical position
    float gOrigin = abs(fract(uniforms.froxelGridOrigin.y) - 0.5) * 2.0; // Green: Grid origin

    float bWorld = 0.0;
    if (rawDepth > 0.0001 && rawDepth < 0.9999) {
      float sceneNdcZ = rawDepth * 2.0 - 1.0;
      float4 sceneClip = float4(ndcX, ndcY, sceneNdcZ, 1.0);
      float4 sceneViewH = uniforms.inverseProjectionMatrix * sceneClip;
      if (abs(sceneViewH.w) > 1.0e-6) {
        float3 sceneView = sceneViewH.xyz / sceneViewH.w;
        float4 sceneWorldRel4 = uniforms.viewToWorldMatrix * float4(sceneView, 0.0);
        float3 worldHit = uniforms.cameraWorldPos.xyz + sceneWorldRel4.xyz;
        bWorld = abs(fract(worldHit.y) - 0.5) * 2.0; // Blue: World hit stability
      }
    }
    return float4(rCam, gOrigin, bWorld, 1.0);
  }

  // Mode 13: HDR_PREVIEW & Modes 14..22: GOD_RAY_COMPONENT_DEBUG
  if (uniforms.debugMode == 13u || (uniforms.debugMode >= 14u && uniforms.debugMode <= 22u)) {
    uint2 depthCoord = min(uint2(in.position.xy), uint2(sceneDepth.get_width() - 1u, sceneDepth.get_height() - 1u));
    float rawDepth = sceneDepth.read(depthCoord);

    float viewW = max(float(sceneDepth.get_width()), 1.0);
    float viewH = max(float(sceneDepth.get_height()), 1.0);
    float ndcX = (in.position.x + 0.5) / viewW * 2.0 - 1.0;
    float ndcY = 1.0 - (in.position.y + 0.5) / viewH * 2.0;

    // Unproject near point (Z=0.0) and far point (Z=1.0) to get exact forward ray direction in view space
    float4 clipNear = float4(ndcX, ndcY, 0.0, 1.0);
    float4 viewNearH = uniforms.inverseProjectionMatrix * clipNear;
    float3 viewNear = viewNearH.xyz / max(abs(viewNearH.w), 1.0e-7);

    float4 clipFar = float4(ndcX, ndcY, 1.0, 1.0);
    float4 viewFarH = uniforms.inverseProjectionMatrix * clipFar;
    float3 viewFar = viewFarH.xyz / max(abs(viewFarH.w), 1.0e-7);

    float3 rayDirView = normalize(viewFar - viewNear);
    float4 rayDirWorld4 = uniforms.viewToWorldMatrix * float4(rayDirView, 0.0);
    float3 rayDirWorld = normalize(rayDirWorld4.xyz);

    float tStart = max(uniforms.nearPlane, 0.05);
    float tEnd = min(uniforms.maxVolumetricDistance, uniforms.csmMaxDistance);
    if (rawDepth > 0.0001 && rawDepth < 0.9999) {
      float sceneNdcZ = rawDepth * 2.0 - 1.0;
      float4 sceneClip = float4(ndcX, ndcY, sceneNdcZ, 1.0);
      float4 sceneViewH = uniforms.inverseProjectionMatrix * sceneClip;
      if (abs(sceneViewH.w) > 1.0e-6) {
        float3 sceneView = sceneViewH.xyz / sceneViewH.w;
        tEnd = min(length(sceneView), uniforms.maxVolumetricDistance);
      }
    }

    // Sun direction vector in world space
    float4 toLightWorld4 = uniforms.viewToWorldMatrix * float4(env.directionAndFlags.xyz, 0.0);
    float3 toLightWorld = normalize(toLightWorld4.xyz);
    float cosTheta = dot(rayDirWorld, toLightWorld);
    float phase = henyeyGreensteinPhase(cosTheta, uniforms.anisotropyG);

    // Mode 16: COMPONENT_PHASE_FUNCTION_ONLY (Visualizes angular forward scattering concentration)
    if (uniforms.debugMode == 16u) {
      float maxPhase = henyeyGreensteinPhase(1.0, uniforms.anisotropyG);
      float phaseNorm = clamp(phase / max(maxPhase, 1.0e-4), 0.0, 1.0);
      return float4(godRayFalseColor(phaseNorm), 1.0);
    }

    // Mode 17: COMPONENT_EXTINCTION_ONLY (Visualizes Beer-Lambert optical transmittance over depth)
    if (uniforms.debugMode == 17u) {
      float transmittance = exp(-uniforms.sigmaExtinction * max(tEnd, 0.0));
      return float4(transmittance, transmittance, transmittance, 1.0);
    }

    float deltaS = max(uniforms.froxelCellSize.x * 0.5, 0.25);
    float s0 = dot(uniforms.cameraWorldPos.xyz, rayDirWorld);
    float kFirst = ceil((s0 + tStart) / deltaS);
    float tFirst = kFirst * deltaS - s0;
    if (tFirst < tStart) {
      tFirst += deltaS;
    }

    // Mode 19: FROXEL_CELL_ID_DEBUG (Each 3D froxel cell has a fixed unique RGB identifier)
    if (uniforms.debugMode == 19u) {
      float3 cellIdColor = float3(0.05, 0.05, 0.05);
      for (uint s = 0u; s < 96u; ++s) {
        float t = tFirst + float(s) * deltaS;
        if (t > tEnd) break;
        float3 worldPos = uniforms.cameraWorldPos.xyz + rayDirWorld * t;
        float3 relPos = (worldPos - uniforms.froxelGridOrigin.xyz) / max(uniforms.froxelCellSize.xyz, float3(0.01));
        float3 v = relPos - 0.5;
        if (v.x >= 0.0 && v.x <= float(uniforms.froxelGridDimensions.x - 1u) &&
            v.y >= 0.0 && v.y <= float(uniforms.froxelGridDimensions.y - 1u) &&
            v.z >= 0.0 && v.z <= float(uniforms.froxelGridDimensions.z - 1u)) {
          uint3 cellId = uint3(floor(v + 0.5));
          cellIdColor = float3(cellId) / float3(uniforms.froxelGridDimensions.xyz - 1u);
          break;
        }
      }
      return float4(cellIdColor, 1.0);
    }

    // Mode 21: FROXEL_WORLD_POSITION_DEBUG (Fixed world coordinates lattice in 3D space)
    if (uniforms.debugMode == 21u) {
      float3 worldCoordColor = float3(0.05, 0.05, 0.05);
      for (uint s = 0u; s < 96u; ++s) {
        float t = tFirst + float(s) * deltaS;
        if (t > tEnd) break;
        float3 worldPos = uniforms.cameraWorldPos.xyz + rayDirWorld * t;
        worldCoordColor = abs(fract(worldPos * 0.5) - 0.5) * 2.0;
        break;
      }
      return float4(worldCoordColor, 1.0);
    }

    float accumulatedLit = 0.0;
    float scatteredRadianceSum = 0.0;
    uint maxSteps = 96u;

    for (uint s = 0u; s < maxSteps; ++s) {
      float t = tFirst + float(s) * deltaS;
      if (t > tEnd) {
        break;
      }
      float3 worldPos = uniforms.cameraWorldPos.xyz + rayDirWorld * t;
      float rawVis = sampleFroxelAtlas(worldPos, visibilityTexture, uniforms);

      // GOD-RAYS-3.1: Crisp shadow boundary extraction to isolate aperture shafts and prevent diffuse room fog
      float shaftVis = smoothstep(0.35, 0.75, rawVis);
      accumulatedLit += shaftVis * deltaS;

      if (shaftVis > 0.001) {
        float transmittance = exp(-uniforms.sigmaExtinction * t);
        scatteredRadianceSum += shaftVis * uniforms.sigmaScattering * phase * transmittance * deltaS;
      }
    }

    // Mode 14: COMPONENT_RAW_VISIBILITY (Fraction of ray path inside CSM illuminated shaft)
    if (uniforms.debugMode == 14u) {
      float rayLength = max(tEnd - tStart, 0.05);
      float rawVis = clamp(accumulatedLit / rayLength, 0.0, 1.0);
      return float4(godRayFalseColor(rawVis), 1.0);
    }

    // Mode 20: RAW_FROXEL_VISIBILITY_ONLY / SUN_VISIBILITY_ONLY (Pure binary ray intersection with lit 3D froxel volume)
    if (uniforms.debugMode == 20u) {
      float hitLit = 0.0;
      for (uint s = 0u; s < maxSteps; ++s) {
        float t = tFirst + float(s) * deltaS;
        if (t > tEnd) break;
        float3 worldPos = uniforms.cameraWorldPos.xyz + rayDirWorld * t;
        float rawVis = sampleFroxelAtlas(worldPos, visibilityTexture, uniforms);
        if (rawVis >= 0.45) {
          hitLit = 1.0;
          break;
        }
      }
      return float4(hitLit, hitLit, hitLit, 1.0);
    }

    // Mode 15: RAW_SCATTERING_DENSITY / COMPONENT_SCATTERING_ONLY (Pure medium density integral without phase function or lighting)
    if (uniforms.debugMode == 15u) {
      float densityIntegral = 0.0;
      for (uint s = 0u; s < maxSteps; ++s) {
        float t = tFirst + float(s) * deltaS;
        if (t > tEnd) break;
        float3 worldPos = uniforms.cameraWorldPos.xyz + rayDirWorld * t;
        float rawVis = sampleFroxelAtlas(worldPos, visibilityTexture, uniforms);
        if (rawVis >= 0.15) {
          densityIntegral += uniforms.sigmaScattering * rawVis * deltaS;
        }
      }
      float normDensity = clamp(densityIntegral * 10.0, 0.0, 1.0);
      return float4(godRayFalseColor(normDensity), 1.0);
    }

    float3 sunRadiance = env.directionalRadiance.rgb;
    if (dot(sunRadiance, sunRadiance) <= 0.001) {
      sunRadiance = float3(1.0, 0.92, 0.78);
    }
    float userIntensity = clamp(uniforms.intensity, 0.0, 1.0);

    // Mode 22: SUN_SHAFT_ONLY (Isolated direct sun light shafts through apertures, strictly 0.0 in shadow)
    if (uniforms.debugMode == 22u) {
      float3 shaftRadiance = scatteredRadianceSum * sunRadiance * (userIntensity * 8.0);
      return float4(shaftRadiance, 0.0);
    }

    // Mode 13: HDR_PREVIEW & Mode 18: COMPONENT_FINAL_RADIANCE
    float3 finalRadiance = scatteredRadianceSum * sunRadiance * (userIntensity * 8.0);
    return float4(finalRadiance, 0.0);
  }

  // Mode 6: STABILITY / Mode 5: GRAYSCALE (Continuous neutral grayscale transfer function)
  if (uniforms.debugMode == 6u || uniforms.debugMode == 5u) {
    float2 visUv = float2(in.uv.x, 1.0 - in.uv.y);
    float v = clamp(visibilityTexture.sample(smp, visUv).r, 0.0, 1.0);
    return float4(v, v, v, 1.0);
  }

  // Mode 4: OVERLAY (World geometry depth shading + Golden Sun Shaft)
  if (uniforms.debugMode == 4u) {
    uint2 depthSize = uint2(sceneDepth.get_width(), sceneDepth.get_height());
    float2 texUv = float2(in.uv.x, 1.0 - in.uv.y);
    uint2 depthCoord = min(uint2(texUv * float2(depthSize)), max(depthSize, uint2(1u)) - 1u);
    float rawDepth = sceneDepth.read(depthCoord);
    float g = 0.0;
    if (rawDepth > 0.0) {
      float ndcX = in.uv.x * 2.0 - 1.0;
      float ndcY = in.uv.y * 2.0 - 1.0;
      float4 clip = float4(ndcX, ndcY, rawDepth, 1.0);
      float4 viewH = uniforms.inverseProjectionMatrix * clip;
      float3 view = viewH.xyz / max(viewH.w, 1.0e-7);
      float dist = length(view);
      g = clamp(1.0 - dist / 32.0, 0.05, 0.6);
    }
    float2 visUv = float2(in.uv.x, 1.0 - in.uv.y);
    float v = clamp(visibilityTexture.sample(smp, visUv).r, 0.0, 1.0);
    float3 shaftColor = float3(1.0, 0.85, 0.4) * v; // Golden sunbeam
    float3 sceneBase = float3(g * 0.4, g * 0.4, g * 0.45);
    return float4(sceneBase + shaftColor, 1.0);
  }

  // Mode 0 & 3: VISIBILITY / SHAFT_MASK (Unmistakable False-Color spectrum)
  float2 visUv = float2(in.uv.x, 1.0 - in.uv.y);
  float v = clamp(visibilityTexture.sample(smp, visUv).r, 0.0, 1.0);
  float3 color = godRayFalseColor(v);
  return float4(color, 1.0);
}

// ---------------------------------------------------------------------------
// GOD-RAYS-2.0 World-Space Froxel Visibility Volume Building Shader
// ---------------------------------------------------------------------------

fragment float4 metallum_god_ray_froxel_build_fs(
  HdrVertexOut in [[stage_in]],
  depth2d<float> shadowCascade0 [[texture(13)]],
  depth2d<float> shadowCascade1 [[texture(14)]],
  depth2d<float> shadowCascade2 [[texture(15)]],
  sampler shadowSampler0 [[sampler(13)]],
  sampler shadowSampler1 [[sampler(14)]],
  sampler shadowSampler2 [[sampler(15)]],
  constant GodRayVisibilityUniforms& uniforms [[buffer(0)]],
  constant MetallumEnvironmentShadowV1& env [[buffer(26)]]
) {
  // Atlas size: 512 x 144 (8x4 grid of 64x36 slices)
  uint px = min(uint(in.position.x), 511u);
  uint py = min(uint(in.position.y), 143u);

  uint tileX = px / 64u;
  uint tileY = py / 36u;
  uint k = tileX + tileY * 8u; // Slice index in [0, 31]
  uint i = px % 64u;          // Voxel X in [0, 63]
  uint j = py % 36u;          // Voxel Y in [0, 35]

  if (k >= uniforms.froxelGridDimensions.z
      || i >= uniforms.froxelGridDimensions.x
      || j >= uniforms.froxelGridDimensions.y) {
    return float4(0.0, 0.0, 0.0, 1.0);
  }

  // World-space center of voxel (i, j, k)
  float3 voxelIndex = float3(float(i) + 0.5, float(j) + 0.5, float(k) + 0.5);
  float3 worldPos = uniforms.froxelGridOrigin.xyz + voxelIndex * uniforms.froxelCellSize.xyz;

  // Transform worldPos to Camera-Relative View space
  float3 camRelPos = worldPos - uniforms.cameraWorldPos.xyz;
  float3 posView = (uniforms.worldToViewMatrix * float4(camRelPos, 0.0)).xyz;

  // Evaluate CSM shadow visibility
  float vis = evaluateVisibilityAtPoint(
    posView, uniforms, env,
    shadowCascade0, shadowSampler0,
    shadowCascade1, shadowSampler1,
    shadowCascade2, shadowSampler2
  );

  return float4(vis, 0.0, 0.0, 1.0);
}
// Opt-in celestial air-scattering prototype. Kept separate from the diagnostic
// visibility/froxel entry points above so production HDR/FI/Spatial can opt in
// without entering the diagnostic presentation path.
// ---------------------------------------------------------------------------

struct GodRayCelestialPrototypeUniforms {
  float4x4 inverseProjectionMatrix;
  float4x4 viewToWorldMatrix;
  float4 cameraOriginView;
  float4 lightDirectionView;
  float4 cameraPhaseModuloAndSpacing; // xyz: camera world coordinate modulo grid spacing; w: spacing
  uint4 sourceAndTargetSize;
  float4 integrationLimits; // near, far, active CSM max, prototype max distance
  float4 medium;            // scattering, extinction, anisotropy, signed scale; negative selects debug view
  float4 waterSurface;      // camera world XZ, water depth, shaft map resolution
  float4 waterField;        // shaft grid size, ice mask width (0 if empty), ice mask world origin XZ
};

static inline bool godRayCelestialUnprojectView(
  float2 textureUv,
  float rawDepth,
  constant GodRayCelestialPrototypeUniforms& uniforms,
  thread float3& viewPosition
) {
  // Depth pixels were rasterized after SPIRV-Cross flipped clip-Y for Metal.
  // Invert that same mapping when reconstructing from top-origin texture UV.
  float2 ndc = float2(textureUv.x * 2.0 - 1.0, textureUv.y * 2.0 - 1.0);
  float4 viewH = uniforms.inverseProjectionMatrix * float4(ndc, rawDepth, 1.0);
  if (!all(isfinite(viewH)) || abs(viewH.w) < 1.0e-7) {
    return false;
  }
  viewPosition = viewH.xyz / viewH.w;
  return all(isfinite(viewPosition));
}

static inline bool godRayCelestialCameraOriginView(
  constant GodRayCelestialPrototypeUniforms& uniforms,
  thread float3& cameraOriginView
) {
  cameraOriginView = uniforms.cameraOriginView.xyz;
  return all(isfinite(cameraOriginView));
}

static inline bool godRayCelestialEndpoint(
  float rawDepth,
  float2 textureUv,
  float3 cameraOriginView,
  constant GodRayCelestialPrototypeUniforms& uniforms,
  float maximumDistance,
  thread float& endpoint
) {
  // Reversed-Z clear depth is exactly zero. NaN, infinity, negative values,
  // and values beyond the depth range are failed evidence, not a sky ray.
  if (!isfinite(rawDepth) || rawDepth < 0.0 || rawDepth > 1.0
      || !isfinite(maximumDistance) || maximumDistance <= 0.0) {
    endpoint = 0.0;
    return false;
  }
  if (rawDepth == 0.0) {
    endpoint = maximumDistance;
    return true;
  }
  float3 sceneView;
  if (!godRayCelestialUnprojectView(textureUv, rawDepth, uniforms, sceneView)) {
    endpoint = 0.0;
    return false;
  }
  float sceneDistance = length(sceneView - cameraOriginView);
  if (!isfinite(sceneDistance) || sceneDistance < 0.0) {
    endpoint = 0.0;
    return false;
  }
  endpoint = min(sceneDistance, maximumDistance);
  return true;
}

static inline bool godRayCelestialSampleCascade(
  float3 positionView,
  float4x4 shadowFromView,
  depth2d<float> shadowCascade,
  sampler shadowSampler,
  thread float& visibility
) {
  float4 clip = shadowFromView * float4(positionView, 1.0);
  if (!all(isfinite(clip)) || clip.w <= 1.0e-6) {
    return false;
  }
  float3 ndc = clip.xyz / clip.w;
  float2 uv = ndc.xy * 0.5 + 0.5;
  if (!all(isfinite(ndc)) || uv.x < 0.001 || uv.x > 0.999
      || uv.y < 0.001 || uv.y > 0.999 || ndc.z < 0.0 || ndc.z > 1.0) {
    return false;
  }
  // The volume has no receiver normal. Compare at the unshifted projected depth.
  // Foliage reserves one lane per 2x2 shadow footprint for transmission.
  // Equal weights cancel that repeating mask even when the ray is almost
  // parallel to the light and successive steps stay on the same lane.
  visibility = dot(shadowCascade.gather_compare(shadowSampler, uv, ndc.z), float4(0.25f));
  return isfinite(visibility);
}

static inline float godRayCelestialVisibility(
  float3 positionView,
  constant GodRayCelestialPrototypeUniforms& uniforms,
  constant MetallumEnvironmentShadowV1& env,
  depth2d<float> shadowCascade0,
  sampler shadowSampler0,
  depth2d<float> shadowCascade1,
  sampler shadowSampler1,
  depth2d<float> shadowCascade2,
  sampler shadowSampler2
) {
  uint cascadeCount = clamp(env.contract.y, 1u, 3u);
  // Cascade splits are camera view-depth planes (the material CSM path uses
  // max(-viewPosition.z, 0)), not radial distances from the eye. Match that
  // convention so off-axis ray samples select the same cascade as surfaces.
  float viewDepth = max(-positionView.z, 0.0);
  float blendFraction = clamp(env.cascadeBlend.x, 0.0, 0.49);
  float nearPlane = max(uniforms.integrationLimits.x, 0.0);
  float split0 = env.cascadeSplits.x;
  float split1 = env.cascadeSplits.y;
  float split2 = env.cascadeSplits.z;
  float cascade1Near = max(nearPlane, split0 * (1.0 - blendFraction));
  float cascade2Near = max(
    nearPlane,
    split1 - (split1 - split0) * blendFraction
  );

  float visibility0 = 0.0;
  float visibility1 = 0.0;
  float visibility2 = 0.0;
  bool valid0 = viewDepth <= split0 && godRayCelestialSampleCascade(
    positionView, env.shadowFromView0, shadowCascade0, shadowSampler0, visibility0
  );
  bool valid1 = cascadeCount > 1u
    && viewDepth >= cascade1Near && viewDepth <= split1
    && godRayCelestialSampleCascade(
      positionView, env.shadowFromView1, shadowCascade1, shadowSampler1, visibility1
    );
  bool valid2 = cascadeCount > 2u
    && viewDepth >= cascade2Near && viewDepth <= split2
    && godRayCelestialSampleCascade(
      positionView, env.shadowFromView2, shadowCascade2, shadowSampler2, visibility2
    );

  // Match the surface CSM overlap to avoid hard bands when an air ray crosses
  // a cascade split. A cascade contributes only when its projected point is
  // inside the map and depth range; missing coverage is never treated as lit.
  if (blendFraction > 0.0 && valid0 && valid1
      && viewDepth >= cascade1Near && viewDepth <= split0) {
    float blend = smoothstep(cascade1Near, split0, viewDepth);
    return mix(visibility0, visibility1, blend);
  }
  if (blendFraction > 0.0 && valid1 && valid2
      && viewDepth >= cascade2Near && viewDepth <= split1) {
    float blend = smoothstep(cascade2Near, split1, viewDepth);
    return mix(visibility1, visibility2, blend);
  }
  if (valid0) {
    return visibility0;
  }
  if (valid1) {
    return visibility1;
  }
  if (valid2) {
    return visibility2;
  }
  // Out-of-range and out-of-map samples are unknown, not evidence of light.
  return 0.0;
}

// The maximum projected span of a 26-block view ray is 26 / sqrt(1 - 0.75^2).
// Keep the visible footprint inside the shaft map through a texel-aligned origin shift.
constant float godRayWaterTraceDistance = 26.0;
constant float godRayShaftMapSpan = 96.0;
constant float godRayShaftCellWidth = 1.3;

static inline float3 godRayWaterLightWorld(
  constant GodRayCelestialPrototypeUniforms& uniforms,
  constant MetallumEnvironmentShadowV1& env
) {
  float3 lightWorld = normalize(
    (uniforms.viewToWorldMatrix * float4(env.directionAndFlags.xyz, 0.0)).xyz
  );
  return metallumWaterRefractedSunV1(lightWorld);
}

static inline float2 godRayShaftMapCenter(float2 projectedEye, float resolution) {
  float texel = godRayShaftMapSpan / resolution;
  return floor(projectedEye / texel) * texel;
}

struct GodRayWaterShaftVertex {
  float4 position [[position]];
  float2 radialOffset;
  float2 entryWorldXZ;
  float intensity [[flat]];
};

vertex GodRayWaterShaftVertex metallum_god_ray_water_shaft_vs(
  uint vertexId [[vertex_id]],
  uint instanceId [[instance_id]],
  constant GodRayCelestialPrototypeUniforms& uniforms [[buffer(0)]],
  constant MetallumEnvironmentShadowV1& env [[buffer(26)]]
) {
  constexpr float2 corners[6] = {
    float2(-1.0, -1.0), float2(1.0, -1.0), float2(1.0, 1.0),
    float2(-1.0, -1.0), float2(1.0, 1.0), float2(-1.0, 1.0)
  };
  float3 light = godRayWaterLightWorld(uniforms, env);
  float2 projectedEye = uniforms.waterSurface.xy + (light.xz / light.y) * uniforms.waterSurface.z;
  float2 mapCenter = godRayShaftMapCenter(projectedEye, uniforms.waterSurface.w);
  uint gridSize = uint(uniforms.waterField.x);
  int2 cell = int2(floor(mapCenter / godRayShaftCellWidth)) - int(gridSize / 2u)
    + int2(instanceId % gridSize, instanceId / gridSize);
  float2 variation = float2(
    metallumWaterHashV1(cell, 255),
    metallumWaterHashV1(cell + int2(53, 137), 255)
  );
  float2 surfacePoint = (float2(cell) + mix(float2(0.18), float2(0.82), variation)) * godRayShaftCellWidth;
  MetallumWaterWaveStateV1 wave = metallumEvaluateWaterWavesCoreV1(
    surfacePoint, env.materialWeatherAndTime.z,
    clamp(env.styleSurfaceAndWave.w, 0.25, 4.0), clamp(env.styleWaterTimingExt.x, 0.0, 3.0),
    env.styleWaterOptics0.y > 0.5 || env.styleWaterOptics0.x < 0.5
  );
  // Waves move the entry point and modulate its brightness. The beam below
  // that point keeps the same direction at every depth.
  surfacePoint -= wave.totalSlope * 2.3;
  float ridge = max(max(wave.causticRidges.x, wave.causticRidges.y), wave.causticRidges.z);
  float strength = max(smoothstep(0.50, 2.20, wave.causticFocusing),
    0.34 * smoothstep(0.86, 0.99, ridge));
  float radius = mix(0.17, 0.33, variation.y * variation.y);
  float2 offset = corners[vertexId];
  float2 ndc = (surfacePoint - mapCenter + offset * radius)
    / (0.5 * godRayShaftMapSpan) * float2(1.0, -1.0);
  GodRayWaterShaftVertex out;
  out.position = float4(ndc, 0.0, 1.0);
  out.radialOffset = offset;
  out.entryWorldXZ = surfacePoint + offset * radius;
  out.intensity = strength * mix(0.55, 1.35, variation.x);
  return out;
}

fragment half metallum_god_ray_water_shaft_fs(
  GodRayWaterShaftVertex in [[stage_in]],
  constant GodRayCelestialPrototypeUniforms& uniforms [[buffer(0)]],
  constant uint* iceColumns [[buffer(1)]]
) {
  int size = int(uniforms.waterField.y);
  if (size > 0) {
    int2 cell = int2(floor(in.entryWorldXZ - uniforms.waterField.zw));
    if (all(cell >= 0) && all(cell < size)) {
      uint column = uint(cell.y * size + cell.x);
      if ((iceColumns[column >> 5u] & (1u << (column & 31u))) != 0u) return half(0.0);
    }
  }
  float feather = 1.0 - saturate(dot(in.radialOffset, in.radialOffset));
  return half(in.intensity * feather * feather);
}

static inline float3 integrateUnderwaterShafts(
  float3 originView,
  float3 rayView,
  float3 rayWorld,
  float start,
  float endpoint,
  texture2d<half> shaftField,
  constant GodRayCelestialPrototypeUniforms& uniforms,
  constant MetallumEnvironmentShadowV1& env,
  depth2d<float> shadowCascade0,
  sampler shadowSampler0,
  depth2d<float> shadowCascade1,
  sampler shadowSampler1,
  depth2d<float> shadowCascade2,
  sampler shadowSampler2
) {
  float waterDepth = uniforms.waterSurface.z;
  if (!isfinite(waterDepth) || waterDepth <= 0.0 || metallumWaterLightRangeV1(waterDepth) <= 0.0
      || env.styleWaterOptics1.w <= 0.0) {
    return float3(0.0);
  }
  float surfaceDistance = rayWorld.y > 0.0 ? waterDepth / rayWorld.y : INFINITY;
  float end = min(min(endpoint, godRayWaterTraceDistance), surfaceDistance);
  if (end <= start) {
    return float3(0.0);
  }

  float3 light = godRayWaterLightWorld(uniforms, env);
  float3 lightView = transpose(float3x3(
    uniforms.viewToWorldMatrix[0].xyz,
    uniforms.viewToWorldMatrix[1].xyz,
    uniforms.viewToWorldMatrix[2].xyz
  )) * light;
  float elevation = dot(env.worldUpAndMedium.xyz, env.directionAndFlags.xyz);
  float weather = max(env.materialWeatherAndTime.x, env.materialWeatherAndTime.y);
  float alignment = dot(light, rayWorld);
  // Looking down a beam would accumulate its scatter over its entire length.
  // Reduce the axial lobe to keep the view along a shaft from washing out.
  float phase = mix(0.54, 1.0, saturate(alignment * 0.5 + 0.5))
    * mix(1.0, 1.65, smoothstep(0.48, 0.92, rayWorld.y))
    * (1.0 - smoothstep(0.945, 0.998, alignment));
  float gain = 0.50 * saturate(env.styleWaterOptics1.w)
    * smoothstep(0.02, 0.65, waterDepth)
    * smoothstep(0.035, 0.20, elevation)
    * (1.0 - smoothstep(0.10, 0.95, weather));
  if (gain <= 0.0) {
    return float3(0.0);
  }

  bool moon = (env.contract.w & 2u) != 0u;
  float3 palette = moon ? float3(0.46, 0.80, 1.0)
    : mix(float3(1.0, 0.74, 0.30), float3(0.38, 1.02, 0.79), smoothstep(0.14, 0.58, elevation));
  float3 radiance = metallum_hdr_finite_nonnegative(env.directionalRadiance.rgb)
    * palette * (moon ? 0.50 : 1.0);
  float3 absorption = (float3(0.115, 0.054, 0.032)
    + max(env.styleWaterAbsorption.rgb, 0.0) * 0.35) / light.y;

  float2 slope = light.xz / light.y;
  float2 projectedEye = uniforms.waterSurface.xy + slope * waterDepth;
  float2 mapCenter = godRayShaftMapCenter(projectedEye, uniforms.waterSurface.w);
  float2 originUv = 0.5 + (projectedEye - mapCenter) / godRayShaftMapSpan;
  float2 directionUv = (rayWorld.xz - slope * rayWorld.y) / godRayShaftMapSpan;
  constexpr sampler shaftSampler(coord::normalized, address::clamp_to_zero, filter::linear);
  float3 surfaceLight = float3(0.0);
  // A displaced translucent surface may already be in the captured scene depth.
  if (surfaceDistance <= godRayWaterTraceDistance && surfaceDistance <= endpoint + 0.24 && waterDepth < 16.0) {
    float surfaceFocus = float(shaftField.sample(shaftSampler, originUv + surfaceDistance * directionUv).r);
    float glow = 0.035 * surfaceFocus * smoothstep(0.35, 0.9, alignment);
    if (glow > 0.001) {
      float surfaceVisibility = godRayCelestialVisibility(
        originView + rayView * surfaceDistance, uniforms, env,
        shadowCascade0, shadowSampler0, shadowCascade1, shadowSampler1, shadowCascade2, shadowSampler2
      );
      surfaceLight = radiance * (gain * metallumWaterLightRangeV1(waterDepth) * glow * surfaceVisibility * exp(-0.11 * surfaceDistance));
    }
  }
  if (phase <= 1.0e-4) {
    return surfaceLight;
  }

  constexpr uint sampleCount = 48u;
  float stepLength = (end - start) / float(sampleCount);
  float lineSampleOffset = stepLength / 3.0;
  float2 lineOffsetUv = lineSampleOffset * directionUv;
  float3 scattering = float3(0.0);
  for (uint i = 0u; i < sampleCount; ++i) {
    float centerDistance = start + (float(i) + 0.5) * stepLength;
    if (centerDistance + lineSampleOffset <= 0.55) {
      continue;
    }
    // Filter the ray's footprint across the slab. A point sample can skip a
    // thin shaft and produces visible rings as the camera moves.
    float2 uv = originUv + centerDistance * directionUv;
    float left = float(shaftField.sample(shaftSampler, uv - lineOffsetUv).r);
    float middle = float(shaftField.sample(shaftSampler, uv).r);
    float right = float(shaftField.sample(shaftSampler, uv + lineOffsetUv).r);
    float sum = left + middle + right;
    if (sum <= 0.006) {
      continue;
    }
    float focus = sum / 3.0;
    float distance = centerDistance + lineSampleOffset * (right - left) / sum;
    float3 viewPoint = originView + rayView * distance;
    float visibility = godRayCelestialVisibility(
      viewPoint, uniforms, env,
      shadowCascade0, shadowSampler0, shadowCascade1, shadowSampler1, shadowCascade2, shadowSampler2
    );
    if (visibility <= 0.0) {
      continue;
    }
    float depth = max(waterDepth - rayWorld.y * distance, 0.0);
    // The incoming air ray must also be unblocked at the beam's refracted
    // entry point. This keeps light from leaking past overhangs at low sun.
    float3 entryView = viewPoint + lightView * (depth / light.y);
    float entryVisibility = godRayCelestialVisibility(
      entryView, uniforms, env,
      shadowCascade0, shadowSampler0, shadowCascade1, shadowSampler1, shadowCascade2, shadowSampler2
    );
    float envelope = smoothstep(0.55, 2.65, distance) * smoothstep(0.02, 0.55, depth);
    // Fade once at the deeper end. Looking up retains the eye fade, while
    // looking down cannot reveal shafts below the last lit receiver.
    float rangeWeight = metallumWaterLightRangeV1(max(waterDepth, depth));
    float amount = min(visibility, entryVisibility) * focus * envelope * rangeWeight;
    scattering += amount * exp(-absorption * depth - 0.14 * distance);
  }
  return scattering * radiance * (gain * phase * stepLength) + surfaceLight;
}

fragment float4 metallum_god_ray_celestial_integrate_fs(
  HdrVertexOut in [[stage_in]],
  depth2d<float> sceneDepth [[texture(0)]],
  texture2d<half> waterShafts [[texture(1)]],
  depth2d<float> shadowCascade0 [[texture(13)]],
  depth2d<float> shadowCascade1 [[texture(14)]],
  depth2d<float> shadowCascade2 [[texture(15)]],
  sampler shadowSampler0 [[sampler(13)]],
  sampler shadowSampler1 [[sampler(14)]],
  sampler shadowSampler2 [[sampler(15)]],
  constant GodRayCelestialPrototypeUniforms& uniforms [[buffer(0)]],
  constant MetallumEnvironmentShadowV1& env [[buffer(26)]]
) {
  uint2 sourceSize = max(uniforms.sourceAndTargetSize.xy, uint2(1u));
  uint2 targetSize = max(uniforms.sourceAndTargetSize.zw, uint2(1u));
  uint2 lowPixel = min(uint2(in.position.xy), targetSize - 1u);
  float2 centerUv = float2(in.uv.x, 1.0 - in.uv.y);

  // Integer-partition the full source footprint. The renderer caps each axis at
  // eight source texels per target texel, so this loop is bounded to 8x8 reads.
  // Reversed-Z's greatest depth is the nearest opaque surface in that footprint.
  // Keep the ray on that same source texel when it wins; otherwise its endpoint and
  // direction describe different camera rays and a nearby roof can erase an aperture.
  float nearestDepth = 0.0;
  bool hasValidDepth = false;
  uint2 footprintStart = (lowPixel * sourceSize) / targetSize;
  uint2 footprintEnd = ((lowPixel + 1u) * sourceSize) / targetSize;
  footprintEnd = min(max(footprintEnd, footprintStart + 1u), sourceSize);
  float2 nearestUv = centerUv;
  for (uint y = footprintStart.y; y < footprintEnd.y; ++y) {
    for (uint x = footprintStart.x; x < footprintEnd.x; ++x) {
      uint2 depthCoord = uint2(x, y);
      float candidateDepth = sceneDepth.read(depthCoord);
      if (isfinite(candidateDepth) && candidateDepth >= 0.0 && candidateDepth <= 1.0) {
        hasValidDepth = true;
      }
      if (isfinite(candidateDepth) && candidateDepth > nearestDepth
          && candidateDepth <= 1.0) {
        nearestDepth = candidateDepth;
        nearestUv = (float2(depthCoord) + 0.5) / float2(sourceSize);
      }
    }
  }
  if (!hasValidDepth) {
    return float4(0.0, 0.0, 0.0, 0.0);
  }

  float maximumDistance = min(
    min(uniforms.integrationLimits.y, uniforms.integrationLimits.z),
    min(uniforms.integrationLimits.w, env.cascadeSplits.w)
  );
  maximumDistance = max(maximumDistance, 0.0);
  float3 cameraOriginView;
  if (!godRayCelestialCameraOriginView(uniforms, cameraOriginView)) {
    return float4(0.0, 0.0, 0.0, 0.0);
  }
  float endpoint = 0.0;
  if (!godRayCelestialEndpoint(
    nearestDepth, nearestUv, cameraOriginView, uniforms, maximumDistance, endpoint
  )) {
    return float4(0.0, 0.0, 0.0, 0.0);
  }
  // Medium ordinals mirror EnvironmentDescriptor.Medium.
  bool underwater = env.worldUpAndMedium.w == 1.0;
  if (endpoint <= 0.0 || uniforms.medium.x <= 0.0
      || (env.worldUpAndMedium.w > 0.5 && !underwater)
      || (env.contract.w & 1u) == 0u
      || env.directionAndFlags.w < 0.5) {
    return float4(0.0, 0.0, 0.0, endpoint);
  }

  float3 nearView;
  if (!godRayCelestialUnprojectView(nearestUv, 1.0, uniforms, nearView)) {
    return float4(0.0, 0.0, 0.0, endpoint);
  }
  float3 nearOffsetView = nearView - cameraOriginView;
  float nearDistance = length(nearOffsetView);
  if (!isfinite(nearDistance) || nearDistance <= 0.0) {
    return float4(0.0, 0.0, 0.0, endpoint);
  }
  float3 rayDirView = nearOffsetView / nearDistance;
  float3 rayDirWorldUnnormalized =
    (uniforms.viewToWorldMatrix * float4(rayDirView, 0.0)).xyz;
  float rayDirWorldLengthSquared = dot(rayDirWorldUnnormalized, rayDirWorldUnnormalized);
  if (!all(isfinite(rayDirView)) || !all(isfinite(rayDirWorldUnnormalized))
      || !isfinite(rayDirWorldLengthSquared) || rayDirWorldLengthSquared <= 1.0e-12) {
    return float4(0.0, 0.0, 0.0, endpoint);
  }
  float3 rayDirWorld = rayDirWorldUnnormalized * rsqrt(rayDirWorldLengthSquared);

  float tStart = max(max(uniforms.integrationLimits.x, 0.05), nearDistance);
  if (underwater) {
    float3 shafts = integrateUnderwaterShafts(
      cameraOriginView, rayDirView, rayDirWorld, tStart, endpoint, waterShafts,
      uniforms, env, shadowCascade0, shadowSampler0, shadowCascade1, shadowSampler1,
      shadowCascade2, shadowSampler2
    );
    return float4(metallum_hdr_finite_nonnegative(shafts), endpoint);
  }

  float marchEnd = endpoint;
  float worldGridSpacing = uniforms.cameraPhaseModuloAndSpacing.w;
  float3 absRayDirection = abs(rayDirWorld);
  uint dominantAxis = absRayDirection.x >= absRayDirection.y
    ? (absRayDirection.x >= absRayDirection.z ? 0u : 2u)
    : (absRayDirection.y >= absRayDirection.z ? 1u : 2u);
  float dominantDirection = rayDirWorld[dominantAxis];
  float dominantMagnitude = max(abs(dominantDirection), 1.0e-4);
  float axisPhase = uniforms.cameraPhaseModuloAndSpacing[dominantAxis];
  float distanceToGridPlane = (dominantDirection >= 0.0
    ? worldGridSpacing - axisPhase
    : axisPhase) / dominantMagnitude;
  if (distanceToGridPlane <= 1.0e-5) {
    distanceToGridPlane = worldGridSpacing / dominantMagnitude;
  }
  float stepLength = worldGridSpacing / dominantMagnitude;
  float gridStepsToStart = ceil((tStart - distanceToGridPlane) / stepLength - 1.0e-6);
  float firstDistance = distanceToGridPlane
    + max(0.0, gridStepsToStart) * stepLength;
  if (firstDistance < tStart - 1.0e-5) {
    firstDistance += stepLength;
  }
  if (abs(firstDistance - tStart) <= 1.0e-5) {
    firstDistance = tStart;
  }

  float3 lightDirectionView = uniforms.lightDirectionView.xyz;
  float viewLightLengthSquared = dot(lightDirectionView, lightDirectionView);
  if (!all(isfinite(lightDirectionView)) || !isfinite(viewLightLengthSquared)
      || viewLightLengthSquared <= 1.0e-12) {
    return float4(0.0, 0.0, 0.0, endpoint);
  }
  lightDirectionView *= rsqrt(viewLightLengthSquared);
  float anisotropy = clamp(uniforms.medium.z, -0.85, 0.85);
  float extinction = max(uniforms.medium.y, 0.0);
  float scatteringCoefficient = uniforms.medium.x;
  float radianceScale = uniforms.medium.w;
  float cosineTheta = clamp(dot(lightDirectionView, rayDirView), -1.0, 1.0);
  float phaseDenominator = max(
    1.0 + anisotropy * anisotropy - 2.0 * anisotropy * cosineTheta,
    1.0e-3
  );
  float phaseFunction = (1.0 - anisotropy * anisotropy)
    / (12.5663706144 * pow(phaseDenominator, 1.5));

  float transmittance = 1.0;
  float3 scattering = float3(0.0);
  float3 directionalRadiance = metallum_hdr_finite_nonnegative(env.directionalRadiance.rgb);
  // Iteration zero covers the clipped interval from the near-plane start to the
  // first world-grid plane. Iterations 1..24 retain the existing grid-aligned
  // segment starts and clip the final segment at the opaque endpoint. Each actual
  // segment is split below, so the prefix and suffix receive the same quadrature.
  for (uint step = 0u; step < 25u; ++step) {
    float segmentStart = step == 0u
      ? tStart
      : firstDistance + float(step - 1u) * stepLength;
    if (segmentStart >= marchEnd) {
      break;
    }
    float segmentEnd = step == 0u
      ? min(firstDistance, marchEnd)
      : min(segmentStart + stepLength, marchEnd);
    float segmentLength = max(segmentEnd - segmentStart, 0.0);
    if (segmentLength <= 0.0) {
      continue;
    }
    float subsegmentLength = segmentLength / 3.0;
    // Three fixed midpoint samples keep the existing segment/grid anchors. The
    // middle sample is the old midpoint; only this bounded march gains visibility
    // calls (at most 25 * 3 per low-resolution pixel).
    for (uint subdivision = 0u; subdivision < 3u; ++subdivision) {
      float subsegmentStart = segmentStart + float(subdivision) * subsegmentLength;
      float sampleDistance = subsegmentStart + 0.5 * subsegmentLength;
      // CSM receives camera-relative view coordinates; avoid reconstructing a large
      // absolute world position in float after the CPU modulo/rebase above.
      float3 positionView = cameraOriginView + rayDirView * sampleDistance;
      float visibility = godRayCelestialVisibility(
        positionView, uniforms, env,
        shadowCascade0, shadowSampler0,
        shadowCascade1, shadowSampler1,
        shadowCascade2, shadowSampler2
      );
      float opticalDepth = extinction * subsegmentLength;
      float segmentTransmittance = exp(-opticalDepth);
      // Integrate Beer-Lambert attenuation over each subsegment's midpoint
      // visibility sample. Use the series near zero to avoid cancellation in
      // 1 - exp(-opticalDepth).
      float attenuatedLength = subsegmentLength;
      if (extinction > 1.0e-6) {
        if (abs(opticalDepth) < 0.25) {
          float attenuationRatio = 1.0 + opticalDepth * (
            -0.5 + opticalDepth * (1.0 / 6.0 + opticalDepth * (
              -1.0 / 24.0 + opticalDepth * (1.0 / 120.0 + opticalDepth * (
                -1.0 / 720.0 + opticalDepth / 5040.0
              ))
            ))
          );
          attenuatedLength *= attenuationRatio;
        } else {
          attenuatedLength = (1.0 - segmentTransmittance) / extinction;
        }
      }
      scattering += directionalRadiance * (transmittance * visibility * phaseFunction
        * scatteringCoefficient * radianceScale * attenuatedLength);
      transmittance *= segmentTransmittance;
    }
  }
  return float4(metallum_hdr_finite_nonnegative(scattering), endpoint);
}

fragment float4 metallum_god_ray_celestial_composite_fs(
  HdrVertexOut in [[stage_in]],
  texture2d<float> lowResolutionRadiance [[texture(0)]],
  depth2d<float> sceneDepth [[texture(1)]],
  constant GodRayCelestialPrototypeUniforms& uniforms [[buffer(0)]]
) {
  uint2 sourceSize = max(uniforms.sourceAndTargetSize.xy, uint2(1u));
  uint2 lowSize = max(uniforms.sourceAndTargetSize.zw, uint2(1u));
  float2 textureUv = float2(in.uv.x, 1.0 - in.uv.y);
  uint2 depthCoord = min(
    uint2(textureUv * float2(sourceSize)), sourceSize - 1u
  );
  float rawDepth = sceneDepth.read(depthCoord);
  float maximumDistance = min(
    min(uniforms.integrationLimits.y, uniforms.integrationLimits.z),
    uniforms.integrationLimits.w
  );
  float3 cameraOriginView;
  if (!godRayCelestialCameraOriginView(uniforms, cameraOriginView)) {
    return float4(0.0);
  }
  float pixelDistance = 0.0;
  if (!godRayCelestialEndpoint(
    rawDepth, (float2(depthCoord) + 0.5) / float2(sourceSize),
    cameraOriginView, uniforms, maximumDistance, pixelDistance
  )) {
    return float4(0.0);
  }

  float2 lowPosition = textureUv * float2(lowSize) - 0.5;
  int2 lowBase = int2(floor(lowPosition));
  float2 fraction = fract(lowPosition);
  float depthRange = max(0.75, pixelDistance * 0.02);
  float3 weightedRadiance = float3(0.0);
  float weightSum = 0.0;
  for (uint y = 0u; y < 2u; ++y) {
    for (uint x = 0u; x < 2u; ++x) {
      int2 tap = clamp(
        lowBase + int2(x, y), int2(0), int2(lowSize) - 1
      );
      float4 sample = lowResolutionRadiance.read(uint2(tap));
      float2 tapFraction = float2(float(x), float(y));
      float2 axisWeight = mix(1.0 - fraction, fraction, tapFraction);
      float spatialWeight = axisWeight.x * axisWeight.y;
      float depthWeight = exp(-abs(sample.a - pixelDistance) / depthRange);
      float weight = spatialWeight * depthWeight;
      weightedRadiance += sample.rgb * weight;
      weightSum += weight;
    }
  }

  if (weightSum <= 1.0e-5) {
    // Nearest-depth reduction can hide the background in all four taps at a
    // silhouette. Look one texel farther for the same surface before giving up.
    // Keep the depth limit so light cannot be borrowed from the occluder.
    weightedRadiance = float3(0.0);
    weightSum = 0.0;
    float inverseDepthLimit = 0.5 / depthRange;
    int2 firstTap = max(lowBase - 1, int2(0));
    int2 lastTap = min(lowBase + 2, int2(lowSize) - 1);
    for (int y = firstTap.y; y <= lastTap.y; ++y) {
      for (int x = firstTap.x; x <= lastTap.x; ++x) {
        int2 tap = int2(x, y);
        int2 offset = tap - lowBase;
        if (all(offset >= 0) && all(offset <= 1)) continue;

        float4 sample = lowResolutionRadiance.read(uint2(tap));
        float depthWeight = saturate(1.0 - abs(sample.a - pixelDistance) * inverseDepthLimit);
        float2 spatialWeight = 2.0 - abs(float2(tap) - lowPosition);
        float weight = spatialWeight.x * spatialWeight.y * depthWeight;
        weightedRadiance += sample.rgb * weight;
        weightSum += weight;
      }
    }
  }

  if (weightSum <= 1.0e-5) {
    // Thin foliage can hide the background in every reduced footprint.
    // Retain scattering over the common near segment of the ray. Never
    // borrow radiance integrated beyond the full-resolution surface.
    weightedRadiance = float3(0.0);
    weightSum = 0.0;
    for (uint y = 0u; y < 2u; ++y) {
      for (uint x = 0u; x < 2u; ++x) {
        int2 tap = clamp(lowBase + int2(x, y), int2(0), int2(lowSize) - 1);
        float4 sample = lowResolutionRadiance.read(uint2(tap));
        float2 axis = mix(1.0 - fraction, fraction, float2(float(x), float(y)));
        float weight = sample.a > 0.0 && sample.a <= pixelDistance ? axis.x * axis.y : 0.0;
        weightedRadiance += sample.rgb * weight;
        weightSum += weight;
      }
    }
  }
  float3 radiance = weightSum > 1.0e-5
    ? weightedRadiance / weightSum
    : float3(0.0);
  // Additive blending writes radiance only; alpha is zero and the source scene is never sampled.
  return float4(metallum_hdr_finite_nonnegative(radiance), 0.0);
}

// Opt-in local scattering uses the current C0 GI brick's selected sources.
// Visibility comes from the current L5 occupancy/optical buffers and exact
// source-to-sample DDA. Missing brick tags and out-of-clipmap segments are dark.
struct GodRayLocalPrototypeUniforms {
  float4x4 inverseProjectionMatrix;
  float4x4 viewToWorldMatrix;
  float4 cameraOriginView;
  float4 sourcePositionAndRadius;
  float4 sourceColorAndIntensity;
  uint4 sourceAndTargetSize;
  float4 integrationLimits; // near, far, max trace distance, sample count
  float4 medium; // extinction, scattering albedo, anisotropy, radiance scale
  uint4 frameAndLightingGeneration;
  uint4 worldGenerationAndDda;
};

// Per-brick static-source membership copied from the cached registry selection. Sources are shared across
// buckets and each ray segment reads only the bucket(s) containing its sample positions.
struct GodRayLocalBatchSource {
  float4 sourcePositionAndRadius;
  float4 sourceColorAndIntensity;
  ulong stableId;
  ulong generationAndEmitter;
};

struct GodRayLocalBatchBrickBucket {
  uint sourceCount;
  uint sourceIndices[16];
};

struct GodRayLocalBatchParams {
  uint4 sourceCountBucketAndRevision;
  int4 giOriginAndCellSize[3];
  GodRayLocalBatchBrickBucket bricks[192];
  GodRayLocalBatchSource sources[3072];
};

static_assert(sizeof(GodRayLocalBatchSource) == 48,
    "Local God-Ray shared source record ABI must stay 48 bytes");
static_assert(sizeof(GodRayLocalBatchBrickBucket) == 68,
    "Local God-Ray per-brick bucket ABI must stay 68 bytes");
static_assert(sizeof(GodRayLocalBatchParams) == 160576,
    "Local God-Ray full GI bucket payload ABI must stay 160576 bytes");

struct GodRayLocalVoxelParams {
  float4x4 worldFromView;
  int4 cameraBlockAndFlags;
  float4 cameraFractionAndMinTrans;
  uint4 caps;
  uint4 proxyAndFrame;
  int4 levelOriginAndSpan0;
  uint4 levelLayout0;
  int4 levelOriginAndSpan1;
  uint4 levelLayout1;
  int4 levelOriginAndSpan2;
  uint4 levelLayout2;
  uint4 contract;
  uint4 worldAndFlags;
};

struct GodRayLocalVoxelLevel {
  int4 originAndSpan;
  uint4 levelLayout;
};

static inline float3 godRayLocalFiniteNonnegative(float3 value) {
  return all(isfinite(value)) ? max(value, 0.0) : float3(0.0);
}

static inline int godRayLocalFloorDiv(int value, int divisor) {
  int quotient = value / divisor;
  int remainder = value % divisor;
  return remainder < 0 ? quotient - 1 : quotient;
}

static inline int godRayLocalPositiveMod(int value, int modulus) {
  int remainder = value % modulus;
  return remainder < 0 ? remainder + modulus : remainder;
}

static inline GodRayLocalVoxelLevel godRayLocalVoxelLevel(
  constant GodRayLocalVoxelParams& voxel,
  uint level
) {
  if (level == 0u) {
    GodRayLocalVoxelLevel result;
    result.originAndSpan = voxel.levelOriginAndSpan0;
    result.levelLayout = voxel.levelLayout0;
    return result;
  }
  if (level == 1u) {
    GodRayLocalVoxelLevel result;
    result.originAndSpan = voxel.levelOriginAndSpan1;
    result.levelLayout = voxel.levelLayout1;
    return result;
  }
  GodRayLocalVoxelLevel result;
  result.originAndSpan = voxel.levelOriginAndSpan2;
  result.levelLayout = voxel.levelLayout2;
  return result;
}

static inline bool godRayLocalVoxelLevelValid(GodRayLocalVoxelLevel level) {
  uint subdivision = level.levelLayout.x;
  uint logicalEdge = level.levelLayout.y;
  uint brickDimension = level.levelLayout.z;
  uint brickBlockEdge = level.levelLayout.w;
  return (subdivision == 1u || subdivision == 2u || subdivision == 4u)
    && logicalEdge >= 32u && logicalEdge <= 384u
    && (logicalEdge & 31u) == 0u
    && brickDimension == logicalEdge / 32u
    && brickDimension > 0u
    && brickBlockEdge == 32u / subdivision
    && level.originAndSpan.w > 0
    && uint(level.originAndSpan.w) == logicalEdge / subdivision
    && all(level.originAndSpan.xyz >= int3(-500000000))
    && all(level.originAndSpan.xyz <= int3(500000000));
}

static inline bool godRayLocalLevelContains(
  GodRayLocalVoxelLevel level,
  int3 cameraBlock,
  float3 startRelative,
  float3 endRelative
) {
  float3 minimum = float3(level.originAndSpan.xyz - cameraBlock);
  float3 maximum = minimum + float(level.originAndSpan.w);
  return all(startRelative >= minimum) && all(startRelative < maximum)
    && all(endRelative >= minimum) && all(endRelative < maximum);
}

static inline uint godRayLocalOccupancyWord(
  uint level,
  uint index,
  device const uint* occupancy0,
  device const uint* occupancy1,
  device const uint* occupancy2
) {
  if (level == 0u) return occupancy0[index];
  if (level == 1u) return occupancy1[index];
  return occupancy2[index];
}

static inline uint godRayLocalOpticalWord(
  uint level,
  uint index,
  device const uint* optical0,
  device const uint* optical1,
  device const uint* optical2
) {
  if (level == 0u) return optical0[index];
  if (level == 1u) return optical1[index];
  return optical2[index];
}

static inline uint4 godRayLocalMetadata(
  uint level,
  uint index,
  device const uint4* metadata0,
  device const uint4* metadata1,
  device const uint4* metadata2
) {
  if (level == 0u) return metadata0[index];
  if (level == 1u) return metadata1[index];
  return metadata2[index];
}

static inline float godRayLocalVoxelVisibility(
  float3 receiverRelative,
  float3 sourceRelative,
  bool emitsFromCenterBlock,
  constant GodRayLocalVoxelParams& voxel,
  constant GodRayLocalPrototypeUniforms& uniforms,
  device const uint* occupancy0,
  device const uint* occupancy1,
  device const uint* occupancy2,
  device const uint* optical0,
  device const uint* optical1,
  device const uint* optical2,
  device const uint4* metadata0,
  device const uint4* metadata1,
  device const uint4* metadata2
) {
  if (!all(isfinite(receiverRelative)) || !all(isfinite(sourceRelative))
      || voxel.caps.x != 5u || voxel.caps.y == 0u || voxel.caps.y > 3u
      || voxel.worldAndFlags.z != 1u
      || any(voxel.proxyAndFrame.zw != uniforms.frameAndLightingGeneration.xy)
      || any(voxel.contract.xy != uniforms.frameAndLightingGeneration.zw)
      || any(voxel.worldAndFlags.xy != uniforms.worldGenerationAndDda.xy)
      || voxel.cameraFractionAndMinTrans.w < 0.0
      || voxel.cameraFractionAndMinTrans.w > 1.0
      || !all(isfinite(voxel.cameraFractionAndMinTrans))) {
    return 0.0;
  }
  int3 cameraBlock = voxel.cameraBlockAndFlags.xyz;
  if (any(cameraBlock < int3(-500000000)) || any(cameraBlock > int3(500000000))) {
    return 0.0;
  }
  float3 unshortened = sourceRelative - receiverRelative;
  float segmentLength = length(unshortened);
  if (!(segmentLength > 0.0001) || !isfinite(segmentLength)
      || segmentLength > uniforms.integrationLimits.z + 0.01) {
    return 0.0;
  }
  float3 direction = unshortened / segmentLength;

  uint selectedLevel = 3u;
  GodRayLocalVoxelLevel level;
  float3 start = float3(0.0);
  float3 end = float3(0.0);
  uint previousSubdivision = 5u;
  for (uint candidateIndex = 0u; candidateIndex < 3u; ++candidateIndex) {
    if (candidateIndex >= voxel.caps.y) break;
    GodRayLocalVoxelLevel candidate = godRayLocalVoxelLevel(voxel, candidateIndex);
    if (!godRayLocalVoxelLevelValid(candidate)
        || candidate.levelLayout.x >= previousSubdivision) {
      return 0.0;
    }
    previousSubdivision = candidate.levelLayout.x;
    if (selectedLevel == 3u && godRayLocalLevelContains(
          candidate, cameraBlock, receiverRelative, sourceRelative)) {
      float voxelSize = 1.0 / float(candidate.levelLayout.x);
      float3 candidateStart = receiverRelative + direction * (voxelSize * 0.02);
      // The actual emitter cell is omitted below. Moving the endpoint towards
      // the receiver could make an adjacent blocking cell look like the emitter.
      if (all(isfinite(candidateStart))
          && dot(sourceRelative - candidateStart, direction) > 0.0
          && godRayLocalLevelContains(candidate, cameraBlock, candidateStart, sourceRelative)) {
        selectedLevel = candidateIndex;
        level = candidate;
        start = candidateStart;
        end = sourceRelative;
      }
    }
  }
  if (selectedLevel == 3u) {
    return 0.0;
  }

  uint subdivision = level.levelLayout.x;
  int subdivisionInt = int(subdivision);
  uint subdivisionShift = subdivision >> 1u;
  int brickDimension = int(level.levelLayout.z);
  int logicalEdge = int(level.levelLayout.y);
  float3 startBlockFloat = floor(start);
  float3 endBlockFloat = floor(end);
  if (any(abs(startBlockFloat) > 1000000.0) || any(abs(endBlockFloat) > 1000000.0)) {
    return 0.0;
  }
  int3 startBlock = int3(startBlockFloat);
  int3 endBlock = int3(endBlockFloat);
  int3 emitterBlock = cameraBlock + endBlock;
  float3 startFraction = fract(start);
  float3 endFraction = fract(end);
  int3 cell = (cameraBlock + startBlock) * subdivisionInt
    + int3(floor(startFraction * float(subdivision)));
  int3 endCell = (cameraBlock + endBlock) * subdivisionInt
    + int3(floor(endFraction * float(subdivision)));
  float3 cellFraction = fract(startFraction * float(subdivision));
  float3 gridDelta = (end - start) * float(subdivision);
  int3 stepDirection = int3(sign(gridDelta));
  float3 absoluteDelta = abs(gridDelta);
  float3 tDelta = select(float3(1.0e30), 1.0 / max(absoluteDelta, 1.0e-30),
                         absoluteDelta > 1.0e-6);
  float3 tMax = select(float3(1.0e30),
      select(cellFraction, 1.0 - cellFraction, float3(stepDirection) > 0.0) * tDelta,
      stepDirection != int3(0));
  // Wrap the starting cell once. DDA advances by at most one cell per axis,
  // so carry the physical coordinate across both ordinary and tied crossings.
  int3 physicalCell = int3(
    godRayLocalPositiveMod(cell.x, logicalEdge),
    godRayLocalPositiveMod(cell.y, logicalEdge),
    godRayLocalPositiveMod(cell.z, logicalEdge));
  float visibility = 1.0;
  int3 previousWorldBlock = int3(0);
  bool hasPreviousWorldBlock = false;
  int3 previousLogicalBrick = int3(0);
  bool hasPreviousLogicalBrick = false;
  uint maxSteps = min(min(uniforms.worldGenerationAndDda.z, voxel.caps.z), 64u);
  if (maxSteps == 0u) {
    return 0.0;
  }

  for (uint step = 0u; step < maxSteps; ++step) {
    // Valid subdivisions are 1, 2, and 4. One brick is always 32 cells.
    int3 worldBlock = cell >> subdivisionShift;
    int3 logicalBrick = cell >> 5u;
    if (!hasPreviousLogicalBrick || any(logicalBrick != previousLogicalBrick)) {
      // logicalEdge is a multiple of the 32-cell brick width. The physical
      // brick and block are therefore the corresponding shifts of physicalCell.
      int3 physicalBrick = physicalCell >> 5u;
      uint metadataIndex = uint(physicalBrick.x
        + brickDimension * (physicalBrick.y + brickDimension * physicalBrick.z));
      uint4 tag = godRayLocalMetadata(selectedLevel, metadataIndex,
        metadata0, metadata1, metadata2);
      if (tag.w == 0u || any(int3(tag.xyz) != logicalBrick)) {
        return 0.0;
      }
      previousLogicalBrick = logicalBrick;
      hasPreviousLogicalBrick = true;
    }
    // The known emitting block cannot occlude its own centered light. Keep
    // exact subvoxel traversal for every other block, including adjacent walls.
    if (all(cell == endCell) || (emitsFromCenterBlock && all(worldBlock == emitterBlock))) {
      return visibility;
    }
    uint occupancyIndex = uint((physicalCell.z * logicalEdge + physicalCell.y)
      * (logicalEdge >> 5) + (physicalCell.x >> 5));
    uint occupancyWord = godRayLocalOccupancyWord(selectedLevel, occupancyIndex,
      occupancy0, occupancy1, occupancy2);
    bool occupied = (occupancyWord & (1u << uint(physicalCell.x & 31))) != 0u;
    if (occupied && (!hasPreviousWorldBlock || any(worldBlock != previousWorldBlock))) {
      int3 physicalBlock = physicalCell >> subdivisionShift;
      int spanBlocks = level.originAndSpan.w;
      uint opticalByteIndex = uint(physicalBlock.x
        + spanBlocks * (physicalBlock.y + spanBlocks * physicalBlock.z));
      uint packedWord = godRayLocalOpticalWord(selectedLevel, opticalByteIndex >> 2u,
        optical0, optical1, optical2);
      uint packedOptical = (packedWord >> ((opticalByteIndex & 3u) * 8u)) & 255u;
      uint materialClass = packedOptical >> 5u;
      uint quantizedTransmittance = packedOptical & 31u;
      if (materialClass == 0u || materialClass > 7u || materialClass == 7u) {
        return 0.0;
      }
      if (materialClass == 1u || quantizedTransmittance == 0u) {
        return 0.0;
      }
      visibility *= float(quantizedTransmittance) * (1.0 / 31.0);
      if (!isfinite(visibility) || visibility <= voxel.cameraFractionAndMinTrans.w) return 0.0;
      previousWorldBlock = worldBlock;
      hasPreviousWorldBlock = true;
    }

    float nextBoundary = min(tMax.x, min(tMax.y, tMax.z));
    if (nextBoundary > 1.0) return visibility;
    float tieLimit = nextBoundary + 1.0e-7;
    bool3 crossed = tMax <= tieLimit;
    int3 cellStep = select(int3(0), stepDirection, crossed);
    tMax = select(tMax, tMax + tDelta, crossed);
    cell += cellStep;
    physicalCell += cellStep;
    physicalCell = select(physicalCell, physicalCell - logicalEdge, physicalCell >= logicalEdge);
    physicalCell = select(physicalCell, physicalCell + logicalEdge, physicalCell < 0);
  }
  // Hitting the hard iteration ceiling before the endpoint is unknown, not clear.
  return 0.0;
}

static inline bool godRayLocalUnprojectView(
  float2 textureUv,
  float rawDepth,
  constant GodRayLocalPrototypeUniforms& uniforms,
  thread float3& viewPosition
) {
  float2 ndc = textureUv * 2.0 - 1.0;
  float4 viewH = uniforms.inverseProjectionMatrix * float4(ndc, rawDepth, 1.0);
  if (!all(isfinite(viewH)) || abs(viewH.w) < 1.0e-7) return false;
  viewPosition = viewH.xyz / viewH.w;
  return all(isfinite(viewPosition));
}

static inline bool godRayLocalCameraOriginView(
  constant GodRayLocalPrototypeUniforms& uniforms,
  thread float3& cameraOriginView
) {
  cameraOriginView = uniforms.cameraOriginView.xyz;
  return all(isfinite(cameraOriginView));
}

static inline bool godRayLocalEndpoint(
  float rawDepth,
  float2 uv,
  float3 cameraOriginView,
  constant GodRayLocalPrototypeUniforms& uniforms,
  thread float& distance
) {
  float maximumDistance = min(uniforms.integrationLimits.z, uniforms.integrationLimits.y);
  if (!isfinite(rawDepth) || rawDepth < 0.0 || rawDepth > 1.0
      || !isfinite(maximumDistance) || maximumDistance <= 0.0) return false;
  if (rawDepth <= 1.0e-7) {
    distance = maximumDistance;
    return true;
  }
  float3 endpointView;
  if (!godRayLocalUnprojectView(uv, rawDepth, uniforms, endpointView)) return false;
  distance = min(length(endpointView - cameraOriginView), maximumDistance);
  return isfinite(distance) && distance > 0.0;
}

static inline bool godRayLocalForegroundOccludes(float worldRawDepth, float foregroundRawDepth) {
  // Metal's reversed-Z clear value is 0. A clear hand depth means there is no
  // foreground sample; it must never be used as a far endpoint or blocker.
  if (!isfinite(foregroundRawDepth) || foregroundRawDepth <= 1.0e-7
      || foregroundRawDepth > 1.0) return false;
  // A real hand/foreground sample in front of a clear world pixel masks that
  // pixel. Otherwise, reversed-Z's larger value is closer to the camera.
  if (!isfinite(worldRawDepth) || worldRawDepth < 0.0 || worldRawDepth > 1.0) return false;
  if (worldRawDepth <= 1.0e-7) return true;
  return foregroundRawDepth > worldRawDepth + 1.0e-6;
}

// A local ray tile owns one RGBA32_UINT depth witness. Mixed footprints keep
// (min depth, max depth, nearest index, farthest index). A fully opaque affine
// footprint stores (center depth, x slope, y slope, tagged center coordinates).
// Metal's 2D texture size fits the two 15-bit pixel coordinates.
static inline bool godRayLocalDepthHasPlane(uint4 witness) {
  return (witness.w & 0xc0000000u) == 0x80000000u;
}

static inline uint2 godRayLocalDepthPlaneCenter(uint4 witness) {
  return uint2(witness.w, witness.w >> 15u) & uint2(0x7fffu);
}

static inline float godRayLocalDepthPlaneTolerance(float a, float b) {
  return max(abs(a), abs(b)) * 7.62939453125e-6; // 64 float epsilons for depth interpolation.
}

static inline float godRayLocalDepthReductionFixtureValue(uint2 pixel, uint fixtureMode) {
  if (fixtureMode == 1u) {
    if (all(pixel == uint2(0u, 0u))) return as_type<float>(0x7fc00000u);
    if (all(pixel == uint2(12u, 8u))) return 1.25;
    if (all(pixel == uint2(11u, 7u))) return -0.25;
    // One isolated thin-wall texel and a separate equal-depth pair exercise
    // both conservative max and stable tie selection in uneven tiles.
    if (all(pixel == uint2(5u, 4u))) return 0.9375;
    if ((all(pixel == uint2(7u, 4u))) || all(pixel == uint2(8u, 4u))) return 0.96875;
    return float(((pixel.x * 7u + pixel.y * 11u) % 29u) + 1u) * 0.03125;
  }
  if (fixtureMode == 2u) {
    if (((pixel.x + pixel.y) % 4u) == 0u) return 0.0;
    if (((pixel.x * 3u + pixel.y) % 7u) == 0u) return as_type<float>(0x7fc00000u);
    if (all(pixel == uint2(16u, 10u))) return 1.0;
    return -1.0;
  }
  if (fixtureMode == 3u) {
    if (pixel.x < 8u) return all(pixel == uint2(3u, 4u)) ? 0.9375 : 0.0;
    return all(pixel == uint2(12u, 5u)) ? 0.0 : 0.9375;
  }
  return 0.0;
}

static inline uint4 godRayLocalDepthReductionForTile(
  depth2d<float, access::read> sceneDepth,
  uint2 tile,
  constant uint4& dimensions,
  uint lane,
  uint fixtureMode,
  threadgroup float* minDepthScratch,
  threadgroup float* maxDepthScratch,
  threadgroup uint* nearestIndexScratch,
  threadgroup uint* farthestIndexScratch,
  threadgroup uint* depthStateScratch,
  threadgroup float4& planeScratch
) {
  uint2 sourceSize = max(dimensions.xy, uint2(1u));
  uint2 targetSize = max(dimensions.zw, uint2(1u));
  uint2 footprintStart = (tile * sourceSize) / targetSize;
  uint2 footprintEnd = min(max(((tile + 1u) * sourceSize) / targetSize,
                               footprintStart + 1u), sourceSize);
  uint2 footprintSize = footprintEnd - footprintStart;
  uint tileTexelCount = footprintSize.x * footprintSize.y;
  uint2 planeCenter = footprintStart + (footprintSize - 1u) / 2u;
  if (lane == 0u) {
    planeScratch = float4(0.0);
    if (fixtureMode == 0u && all(footprintSize > 1u)
        && all(sourceSize <= 32768u)) {
      float base = sceneDepth.read(footprintStart);
      float dx = sceneDepth.read(uint2(footprintEnd.x - 1u, footprintStart.y)) - base;
      float dy = sceneDepth.read(uint2(footprintStart.x, footprintEnd.y - 1u)) - base;
      float centerDepth = sceneDepth.read(planeCenter);
      if (base > 1.0e-7 && centerDepth > 1.0e-7
          && all(isfinite(float4(base, dx, dy, centerDepth)))) {
        float2 slope = float2(dx, dy) / float2(footprintSize - 1u);
        planeScratch = float4(base, slope, centerDepth);
      }
    }
  }
  threadgroup_barrier(mem_flags::mem_threadgroup);
  float4 plane = planeScratch;
  float laneMinDepth = INFINITY;
  float laneMaxDepth = 0.0;
  uint laneNearestIndex = 0xffffffffu;
  uint laneFarthestIndex = 0xffffffffu;
  uint laneDepthState = 0u;

  // A lane handles zero, one, or a few texels. The bounded inner loop keeps
  // behavior valid for larger tile sizes while the current 20x20 footprint
  // needs at most two reads per lane.
  for (uint localIndex = lane; localIndex < tileTexelCount; localIndex += 256u) {
    uint2 pixel = footprintStart + uint2(localIndex % footprintSize.x,
                                         localIndex / footprintSize.x);
    float candidateDepth = fixtureMode == 0u
      ? sceneDepth.read(pixel)
      : godRayLocalDepthReductionFixtureValue(pixel, fixtureMode);
    if (!isfinite(candidateDepth) || candidateDepth < 0.0 || candidateDepth > 1.0) {
      laneDepthState |= 2u;
      continue;
    }
    laneDepthState |= 1u;
    if (plane.w > 0.0) {
      float predicted = plane.x + dot(plane.yz, float2(pixel - footprintStart));
      if (!(candidateDepth > 1.0e-7)
          || abs(predicted - candidateDepth) > godRayLocalDepthPlaneTolerance(predicted, candidateDepth)) {
        laneDepthState |= 2u;
      }
    }
    if (candidateDepth < laneMinDepth) {
      laneMinDepth = candidateDepth;
      laneFarthestIndex = pixel.y * sourceSize.x + pixel.x;
    } else if (candidateDepth == laneMinDepth) {
      laneFarthestIndex = min(laneFarthestIndex, pixel.y * sourceSize.x + pixel.x);
    }
    // Match the original serial scan: depth zero has no winner, and equal
    // maxima keep the earliest y/x pixel encountered.
    if (candidateDepth > laneMaxDepth) {
      laneMaxDepth = candidateDepth;
      laneNearestIndex = pixel.y * sourceSize.x + pixel.x;
    } else if (candidateDepth > 0.0 && candidateDepth == laneMaxDepth) {
      laneNearestIndex = min(laneNearestIndex, pixel.y * sourceSize.x + pixel.x);
    }
  }
  minDepthScratch[lane] = laneMinDepth;
  maxDepthScratch[lane] = laneMaxDepth;
  nearestIndexScratch[lane] = laneNearestIndex;
  farthestIndexScratch[lane] = laneFarthestIndex;
  depthStateScratch[lane] = laneDepthState;

  for (uint stride = 128u; stride > 0u; stride >>= 1u) {
    threadgroup_barrier(mem_flags::mem_threadgroup);
    if (lane < stride) {
      uint other = lane + stride;
      float otherMax = maxDepthScratch[other];
      float otherMin = minDepthScratch[other];
      if (otherMax > maxDepthScratch[lane]) {
        maxDepthScratch[lane] = otherMax;
        nearestIndexScratch[lane] = nearestIndexScratch[other];
      } else if (otherMax == maxDepthScratch[lane]) {
        nearestIndexScratch[lane] = min(nearestIndexScratch[lane], nearestIndexScratch[other]);
      }
      if (otherMin < minDepthScratch[lane]) {
        minDepthScratch[lane] = otherMin;
        farthestIndexScratch[lane] = farthestIndexScratch[other];
      } else if (otherMin == minDepthScratch[lane]) {
        farthestIndexScratch[lane] = min(farthestIndexScratch[lane], farthestIndexScratch[other]);
      }
      depthStateScratch[lane] |= depthStateScratch[other];
    }
  }
  threadgroup_barrier(mem_flags::mem_threadgroup);
  if (lane != 0u) return uint4(0u);
  if (plane.w > 0.0 && depthStateScratch[0] == 1u) {
    uint markedCenter = 0x80000000u | planeCenter.x | (planeCenter.y << 15u);
    return uint4(as_type<uint>(plane.w), as_type<uint>(plane.y),
                 as_type<uint>(plane.z), markedCenter);
  }
  bool hasDepth = (depthStateScratch[0] & 1u) != 0u;
  return uint4(as_type<uint>(hasDepth ? minDepthScratch[0] : 0.0),
               as_type<uint>(maxDepthScratch[0]), nearestIndexScratch[0],
               hasDepth ? farthestIndexScratch[0] : 0xffffffffu);
}

kernel void metallum_god_ray_local_depth_reduce_v1(
  depth2d<float, access::read> sceneDepth [[texture(0)]],
  texture2d<uint, access::write> reducedDepth [[texture(1)]],
  constant uint4& dimensions [[buffer(0)]],
  constant uint4& tileRegion [[buffer(1)]],
  uint2 dispatchTile [[threadgroup_position_in_grid]],
  uint lane [[thread_index_in_threadgroup]]
) {
  threadgroup float minDepthScratch[256];
  threadgroup float maxDepthScratch[256];
  threadgroup uint nearestIndexScratch[256];
  threadgroup uint farthestIndexScratch[256];
  threadgroup uint depthStateScratch[256];
  threadgroup float4 planeScratch;
  uint2 tile = tileRegion.xy + dispatchTile;
  uint4 reduced = godRayLocalDepthReductionForTile(
    sceneDepth, tile, dimensions, lane, 0u,
    minDepthScratch, maxDepthScratch, nearestIndexScratch, farthestIndexScratch,
    depthStateScratch, planeScratch);
  if (lane == 0u) reducedDepth.write(reduced, tile);
}

static inline float4 godRayLocalIntegrateSample(
  uint2 lowPixel,
  bool farCandidate,
  depth2d<float> sceneDepth,
  texture2d<uint, access::read> reducedDepth,
  constant GodRayLocalPrototypeUniforms& uniforms,
  constant GodRayLocalVoxelParams& voxel,
  device const uint* occupancy0,
  device const uint* occupancy1,
  device const uint* occupancy2,
  device const uint* optical0,
  device const uint* optical1,
  device const uint* optical2,
  device const uint4* metadata0,
  device const uint4* metadata1,
  device const uint4* metadata2
) {
  uint2 sourceSize = max(uniforms.sourceAndTargetSize.xy, uint2(1u));
  uint2 targetSize = max(uniforms.sourceAndTargetSize.zw, uint2(1u));
  lowPixel = min(lowPixel, targetSize - 1u);
  uint4 reduced = reducedDepth.read(lowPixel);
  if (reduced.w == 0xffffffffu) return float4(0.0);
  float nearestDepth;
  float2 nearestUv;
  if (godRayLocalDepthHasPlane(reduced)) {
    if (farCandidate) return float4(0.0);
    nearestDepth = as_type<float>(reduced.x);
    nearestUv = (float2(godRayLocalDepthPlaneCenter(reduced)) + 0.5) / float2(sourceSize);
  } else if (farCandidate) {
    uint farthestIndex = reduced.w;
    uint2 farthestPixel = uint2(farthestIndex % sourceSize.x, farthestIndex / sourceSize.x);
    float farthestDepth = sceneDepth.read(farthestPixel);
    float2 farthestUv = (float2(farthestPixel) + 0.5) / float2(sourceSize);
    float nearestDepthForRange = as_type<float>(reduced.y);
    uint nearestIndex = reduced.z;
    float2 nearestUvForRange = nearestIndex != 0xffffffffu
      ? (float2(uint2(nearestIndex % sourceSize.x, nearestIndex / sourceSize.x)) + 0.5)
          / float2(sourceSize)
      : (float2(lowPixel) + 0.5) / float2(targetSize);
    float3 cameraOriginForRange;
    float nearestEndpointForRange;
    float farthestEndpointForRange;
    if (!godRayLocalCameraOriginView(uniforms, cameraOriginForRange)
        || !godRayLocalEndpoint(nearestDepthForRange, nearestUvForRange,
                                cameraOriginForRange, uniforms, nearestEndpointForRange)
        || !godRayLocalEndpoint(farthestDepth, farthestUv,
                                cameraOriginForRange, uniforms, farthestEndpointForRange)) {
      return float4(0.0);
    }
    float heterogeneityRange = max(0.75, nearestEndpointForRange * 0.02);
    if (farthestEndpointForRange <= nearestEndpointForRange + heterogeneityRange) {
      return float4(0.0);
    }
    nearestDepth = farthestDepth;
    nearestUv = farthestUv;
  } else {
    nearestDepth = as_type<float>(reduced.y);
    if (reduced.z != 0xffffffffu) {
      uint nearestIndex = reduced.z;
      uint2 nearestPixel = uint2(nearestIndex % sourceSize.x, nearestIndex / sourceSize.x);
      nearestUv = (float2(nearestPixel) + 0.5) / float2(sourceSize);
    } else {
      nearestUv = (float2(lowPixel) + 0.5) / float2(targetSize);
    }
  }
  float3 cameraOriginView;
  if (!godRayLocalCameraOriginView(uniforms, cameraOriginView)) return float4(0.0);
  float endpoint;
  if (!godRayLocalEndpoint(nearestDepth, nearestUv, cameraOriginView, uniforms, endpoint)) {
    return float4(0.0);
  }
  float3 nearView;
  if (!godRayLocalUnprojectView(nearestUv, 1.0, uniforms, nearView)) {
    return float4(0.0, 0.0, 0.0, endpoint);
  }
  float3 nearOffset = nearView - cameraOriginView;
  float nearDistance = length(nearOffset);
  if (!(nearDistance > 0.0) || !isfinite(nearDistance) || endpoint <= nearDistance) {
    return float4(0.0, 0.0, 0.0, endpoint);
  }
  float3 rayDirectionView = nearOffset / nearDistance;
  float3 rayDirectionWorldRaw = (uniforms.viewToWorldMatrix * float4(rayDirectionView, 0.0)).xyz;
  float directionLengthSquared = dot(rayDirectionWorldRaw, rayDirectionWorldRaw);
  if (!all(isfinite(rayDirectionWorldRaw)) || !(directionLengthSquared > 1.0e-12)) {
    return float4(0.0, 0.0, 0.0, endpoint);
  }
  float3 rayDirectionWorld = rayDirectionWorldRaw * rsqrt(directionLengthSquared);
  uint sampleCount = clamp(uint(uniforms.integrationLimits.w), 1u, 12u);
  float startDistance = max(nearDistance, uniforms.integrationLimits.x);
  float3 sourceRelative = uniforms.sourcePositionAndRadius.xyz;
  float sourceRadius = uniforms.sourcePositionAndRadius.w;
  float3 cameraRelative = voxel.cameraFractionAndMinTrans.xyz
    + (voxel.worldFromView * float4(cameraOriginView, 0.0)).xyz;
  float3 sourceFromCamera = sourceRelative - cameraRelative;
  float sourceProjection = dot(sourceFromCamera, rayDirectionWorld);
  float sourcePerpendicularSquared = max(
    dot(sourceFromCamera, sourceFromCamera) - sourceProjection * sourceProjection,
    0.0
  );
  float sourceRadiusSquared = sourceRadius * sourceRadius;
  if (!all(isfinite(sourceFromCamera)) || !isfinite(sourceProjection)
      || !isfinite(sourcePerpendicularSquared) || !isfinite(sourceRadiusSquared)
      || sourceRadius <= 0.0 || sourcePerpendicularSquared >= sourceRadiusSquared) {
    return float4(0.0, 0.0, 0.0, endpoint);
  }
  float sourceHalfChord = sqrt(max(sourceRadiusSquared - sourcePerpendicularSquared, 0.0));
  float integrationStart = max(startDistance, sourceProjection - sourceHalfChord);
  float integrationEnd = min(endpoint, sourceProjection + sourceHalfChord);
  integrationEnd = min(integrationEnd, uniforms.integrationLimits.z);
  if (!isfinite(integrationStart) || !isfinite(integrationEnd)
      || integrationEnd <= integrationStart) {
    return float4(0.0, 0.0, 0.0, endpoint);
  }
  // Local light has finite support. Spend the fixed sample budget only on the
  // visible part of the ray that intersects its world-space influence sphere.
  float sampleDistanceSpan = integrationEnd - integrationStart;
  float extinction = isfinite(uniforms.medium.x) ? max(uniforms.medium.x, 0.0) : 0.0;
  float scatteringAlbedo = isfinite(uniforms.medium.y)
    ? clamp(uniforms.medium.y, 0.0, 1.0) : 0.0;
  float scatteringCoefficient = extinction * scatteringAlbedo;
  float sourceIntensity = uniforms.sourceColorAndIntensity.w;
  float anisotropy = clamp(uniforms.medium.z, -0.85, 0.85);
  float3 radiance = float3(0.0);
  for (uint sampleIndex = 0u; sampleIndex < sampleCount; ++sampleIndex) {
    float sampleDistance = integrationStart
      + (float(sampleIndex) + 0.5) * sampleDistanceSpan / float(sampleCount);
    float3 sampleView = cameraOriginView + rayDirectionView * sampleDistance;
    float3 sampleRelative = voxel.cameraFractionAndMinTrans.xyz
      + (voxel.worldFromView * float4(sampleView, 0.0)).xyz;
    float3 toSource = sourceRelative - sampleRelative;
    float sourceDistance = length(toSource);
    if (!(sourceDistance > 1.0e-4) || !isfinite(sourceDistance)
        || sourceDistance >= sourceRadius) continue;
    float visibility = godRayLocalVoxelVisibility(
      sampleRelative, sourceRelative, uniforms.worldGenerationAndDda.w != 0u, voxel, uniforms,
      occupancy0, occupancy1, occupancy2,
      optical0, optical1, optical2,
      metadata0, metadata1, metadata2);
    if (visibility <= 0.0) continue;
    float3 lightToEye = toSource / sourceDistance;
    float cosineTheta = clamp(dot(lightToEye, rayDirectionWorld), -1.0, 1.0);
    float phaseDenominator = max(1.0 + anisotropy * anisotropy
      - 2.0 * anisotropy * cosineTheta, 1.0e-3);
    float phase = (1.0 - anisotropy * anisotropy)
      / (12.5663706144 * pow(phaseDenominator, 1.5));
    float normalizedRange = sourceDistance / sourceRadius;
    float rangeWeight = pow(max(1.0 - normalizedRange * normalizedRange, 0.0), 2.0);
    float pointAttenuation = rangeWeight / (1.0 + sourceDistance * sourceDistance);
    float viewTransmittance = exp(-extinction * sampleDistance);
    float sourcePathTransmittance = exp(-extinction * sourceDistance);
    float stepLength = sampleDistanceSpan / float(sampleCount);
    radiance += godRayLocalFiniteNonnegative(uniforms.sourceColorAndIntensity.rgb)
      * (sourceIntensity * scatteringCoefficient * uniforms.medium.w * phase
         * pointAttenuation * visibility * viewTransmittance
         * sourcePathTransmittance * stepLength);
  }
  return float4(godRayLocalFiniteNonnegative(radiance), endpoint);
}

static inline int godRayLocalGiBrickForSample(
  device const GodRayLocalBatchParams& batch,
  float3 sampleRelative,
  uint cascade
) {
  if (cascade >= 3u) return -1;
  int4 originAndCellSize = batch.giOriginAndCellSize[cascade];
  int cellSize = originAndCellSize.w;
  if (cellSize != 1 && cellSize != 4 && cellSize != 8) return -1;
  float3 floored = floor(sampleRelative);
  if (!all(isfinite(floored)) || any(abs(floored) > 1000000.0)) return -1;
  int3 cell = int3(
    godRayLocalFloorDiv(int(floored.x) - originAndCellSize.x, cellSize),
    godRayLocalFloorDiv(int(floored.y) - originAndCellSize.y, cellSize),
    godRayLocalFloorDiv(int(floored.z) - originAndCellSize.z, cellSize)
  );
  if (any(cell < int3(0)) || any(cell >= int3(32))) return -1;
  int3 brick = cell / int3(8);
  return int(cascade) * 64 + (brick.z * 4 + brick.y) * 4 + brick.x;
}

static inline float godRayLocalNextGiBrickBoundary(
  device const GodRayLocalBatchParams& batch,
  float3 cameraRelative,
  float3 rayDirectionWorld,
  float currentDistance,
  float endDistance
) {
  float nextDistance = endDistance;
  for (uint cascade = 0u; cascade < 3u; ++cascade) {
    int4 originAndCellSize = batch.giOriginAndCellSize[cascade];
    float brickSpan = float(originAndCellSize.w * 8);
    for (uint axis = 0u; axis < 3u; ++axis) {
      float direction = rayDirectionWorld[axis];
      if (abs(direction) < 1.0e-6) continue;
      float point = cameraRelative[axis] + direction * currentDistance;
      float gridPosition = (point - float(originAndCellSize[axis])) / brickSpan;
      float brickCoordinate = direction > 0.0
        ? floor(gridPosition) : ceil(gridPosition) - 1.0;
      float boundaryCoordinate = float(originAndCellSize[axis])
        + (direction > 0.0 ? brickCoordinate + 1.0 : brickCoordinate) * brickSpan;
      float boundaryDistance = (boundaryCoordinate - cameraRelative[axis]) / direction;
      if (isfinite(boundaryDistance) && boundaryDistance > currentDistance + 1.0e-3) {
        nextDistance = min(nextDistance, boundaryDistance);
      }
    }
  }
  return min(nextDistance, endDistance);
}

struct GodRayLocalSegmentSummary {
  uint sourceCount;
  uint unionCount;
  float unionLength;
};

static inline GodRayLocalSegmentSummary godRayLocalBuildSegmentIntervals(
  device const GodRayLocalBatchParams& batch,
  float3 cameraRelative,
  float3 rayDirectionWorld,
  float segmentStart,
  float segmentEnd,
  uint sourcePoolCount,
  thread uint* sourceIndices,
  thread float* sourceStarts,
  thread float* sourceEnds,
  thread float* intervalStarts,
  thread float* intervalEnds,
  thread uint* unionSampleCounts,
  thread bool* invalidSelection
) {
  GodRayLocalSegmentSummary summary = { 0u, 0u, 0.0 };
  float segmentMidpoint = (segmentStart + segmentEnd) * 0.5;
  float3 sampleRelative = cameraRelative + rayDirectionWorld * segmentMidpoint;
  uint candidateCount = 0u;
  uint4 candidateIdBits = uint4(0u);
  for (uint cascade = 0u; cascade < 3u; ++cascade) {
    int brickId = godRayLocalGiBrickForSample(batch, sampleRelative, cascade);
    if (brickId < 0) continue;
    GodRayLocalBatchBrickBucket bucket = batch.bricks[uint(brickId)];
    if (bucket.sourceCount > 16u) {
      *invalidSelection = true;
      return summary;
    }
    for (uint slot = 0u; slot < bucket.sourceCount; ++slot) {
      uint sourceIndex = bucket.sourceIndices[slot];
      if (sourceIndex >= sourcePoolCount) {
        *invalidSelection = true;
        return summary;
      }
      GodRayLocalBatchSource source = batch.sources[sourceIndex];
      ulong stableId = source.stableId;
      if (stableId == 0ul) {
        *invalidSelection = true;
        return summary;
      }
      uint hash = uint(stableId) ^ uint(stableId >> 32u);
      hash ^= hash >> 16u;
      uint bit = hash & 127u;
      uint word = bit >> 5u;
      uint mask = 1u << (bit & 31u);
      bool duplicate = false;
      // A missing bit proves there was no equal ID. On collisions, keep the
      // exact stable-ID and generation checks before deduplicating.
      if ((candidateIdBits[word] & mask) != 0u) {
        for (uint prior = 0u; prior < candidateCount; ++prior) {
          GodRayLocalBatchSource previous = batch.sources[sourceIndices[prior]];
          if (previous.stableId != stableId) continue;
          if (previous.generationAndEmitter != source.generationAndEmitter) {
            *invalidSelection = true;
            return summary;
          }
          duplicate = true;
          break;
        }
      }
      candidateIdBits[word] |= mask;
      // Cascades are visited fine-to-coarse. Equal stable-ID/generation records share one pool
      // entry, while sources admitted only by a coarser brick remain in the segment set.
      if (duplicate) continue;
      if (candidateCount >= 48u) {
        *invalidSelection = true;
        return summary;
      }
      sourceIndices[candidateCount++] = sourceIndex;
    }
  }
  uint activeCount = 0u;
  for (uint sourceIndex = 0u; sourceIndex < candidateCount; ++sourceIndex) {
    float4 positionAndRadius = batch.sources[sourceIndices[sourceIndex]].sourcePositionAndRadius;
    float3 sourceFromCamera = positionAndRadius.xyz - cameraRelative;
    float sourceProjection = dot(sourceFromCamera, rayDirectionWorld);
    float sourcePerpendicularSquared = max(
      dot(sourceFromCamera, sourceFromCamera) - sourceProjection * sourceProjection, 0.0
    );
    float sourceRadiusSquared = positionAndRadius.w * positionAndRadius.w;
    if (!all(isfinite(sourceFromCamera)) || !isfinite(sourceProjection)
        || !isfinite(sourcePerpendicularSquared) || !isfinite(sourceRadiusSquared)
        || !(positionAndRadius.w > 0.0) || sourcePerpendicularSquared >= sourceRadiusSquared) continue;
    float halfChord = sqrt(max(sourceRadiusSquared - sourcePerpendicularSquared, 0.0));
    float chordStart = max(segmentStart, sourceProjection - halfChord);
    float chordEnd = min(segmentEnd, sourceProjection + halfChord);
    if (!isfinite(chordStart) || !isfinite(chordEnd) || chordEnd <= chordStart) continue;
    // Compact intersecting sources in their original shading order. The write
    // index cannot overtake the source index, so unread candidates stay intact.
    sourceIndices[activeCount] = sourceIndices[sourceIndex];
    sourceStarts[activeCount] = chordStart;
    sourceEnds[activeCount] = chordEnd;
    ++activeCount;
    // Maintain the sorted union directly. Overlapping light spheres usually
    // produce one interval, even if all 48 candidates intersect this segment.
    uint first = 0u;
    while (first < summary.unionCount && intervalEnds[first] < chordStart) ++first;
    uint past = first;
    while (past < summary.unionCount && intervalStarts[past] <= chordEnd) {
      chordStart = min(chordStart, intervalStarts[past]);
      chordEnd = max(chordEnd, intervalEnds[past]);
      ++past;
    }
    uint merged = past - first;
    if (merged == 0u) {
      for (uint at = summary.unionCount; at > first; --at) {
        intervalStarts[at] = intervalStarts[at - 1u];
        intervalEnds[at] = intervalEnds[at - 1u];
      }
      ++summary.unionCount;
    } else if (merged > 1u) {
      for (uint at = past; at < summary.unionCount; ++at) {
        intervalStarts[at - merged + 1u] = intervalStarts[at];
        intervalEnds[at - merged + 1u] = intervalEnds[at];
      }
      summary.unionCount -= merged - 1u;
    }
    intervalStarts[first] = chordStart;
    intervalEnds[first] = chordEnd;
  }
  summary.sourceCount = activeCount;

  for (uint unionIndex = 0u; unionIndex < summary.unionCount; ++unionIndex) {
    unionSampleCounts[unionIndex] = 1u;
    summary.unionLength += intervalEnds[unionIndex] - intervalStarts[unionIndex];
  }
  return summary;
}

static inline float4 godRayLocalIntegrateBatchSample(
  uint2 lowPixel,
  bool farCandidate,
  depth2d<float> sceneDepth,
  texture2d<uint, access::read> reducedDepth,
  constant GodRayLocalPrototypeUniforms& uniforms,
  device const GodRayLocalBatchParams& batch,
  constant GodRayLocalVoxelParams& voxel,
  device const uint* occupancy0,
  device const uint* occupancy1,
  device const uint* occupancy2,
  device const uint* optical0,
  device const uint* optical1,
  device const uint* optical2,
  device const uint4* metadata0,
  device const uint4* metadata1,
  device const uint4* metadata2
) {
  uint sourcePoolCount = batch.sourceCountBucketAndRevision.x;
  uint bucketCount = batch.sourceCountBucketAndRevision.y;
  if (sourcePoolCount == 0u || sourcePoolCount > 3072u || bucketCount != 192u) {
    return float4(0.0);
  }
  uint2 sourceSize = max(uniforms.sourceAndTargetSize.xy, uint2(1u));
  uint2 targetSize = max(uniforms.sourceAndTargetSize.zw, uint2(1u));
  lowPixel = min(lowPixel, targetSize - 1u);
  uint4 reduced = reducedDepth.read(lowPixel);
  if (reduced.w == 0xffffffffu) return float4(0.0);
  float nearestDepth;
  float2 nearestUv;
  if (godRayLocalDepthHasPlane(reduced)) {
    if (farCandidate) return float4(0.0);
    nearestDepth = as_type<float>(reduced.x);
    nearestUv = (float2(godRayLocalDepthPlaneCenter(reduced)) + 0.5) / float2(sourceSize);
  } else if (farCandidate) {
    uint farthestIndex = reduced.w;
    uint2 farthestPixel = uint2(farthestIndex % sourceSize.x, farthestIndex / sourceSize.x);
    float farthestDepth = sceneDepth.read(farthestPixel);
    float2 farthestUv = (float2(farthestPixel) + 0.5) / float2(sourceSize);
    float nearestDepthForRange = as_type<float>(reduced.y);
    uint nearestIndex = reduced.z;
    float2 nearestUvForRange = nearestIndex != 0xffffffffu
      ? (float2(uint2(nearestIndex % sourceSize.x, nearestIndex / sourceSize.x)) + 0.5)
          / float2(sourceSize)
      : (float2(lowPixel) + 0.5) / float2(targetSize);
    float3 cameraOriginForRange;
    float nearestEndpointForRange;
    float farthestEndpointForRange;
    if (!godRayLocalCameraOriginView(uniforms, cameraOriginForRange)
        || !godRayLocalEndpoint(nearestDepthForRange, nearestUvForRange,
                                cameraOriginForRange, uniforms, nearestEndpointForRange)
        || !godRayLocalEndpoint(farthestDepth, farthestUv,
                                cameraOriginForRange, uniforms, farthestEndpointForRange)) {
      return float4(0.0);
    }
    float heterogeneityRange = max(0.75, nearestEndpointForRange * 0.02);
    if (farthestEndpointForRange <= nearestEndpointForRange + heterogeneityRange) {
      return float4(0.0);
    }
    nearestDepth = farthestDepth;
    nearestUv = farthestUv;
  } else {
    nearestDepth = as_type<float>(reduced.y);
    if (reduced.z != 0xffffffffu) {
      uint nearestIndex = reduced.z;
      uint2 nearestPixel = uint2(nearestIndex % sourceSize.x, nearestIndex / sourceSize.x);
      nearestUv = (float2(nearestPixel) + 0.5) / float2(sourceSize);
    } else {
      nearestUv = (float2(lowPixel) + 0.5) / float2(targetSize);
    }
  }
  float3 cameraOriginView;
  if (!godRayLocalCameraOriginView(uniforms, cameraOriginView)) return float4(0.0);
  float endpoint;
  if (!godRayLocalEndpoint(nearestDepth, nearestUv, cameraOriginView, uniforms, endpoint)) {
    return float4(0.0);
  }
  float3 nearView;
  if (!godRayLocalUnprojectView(nearestUv, 1.0, uniforms, nearView)) {
    return float4(0.0, 0.0, 0.0, endpoint);
  }
  float3 nearOffset = nearView - cameraOriginView;
  float nearDistance = length(nearOffset);
  if (!(nearDistance > 0.0) || !isfinite(nearDistance) || endpoint <= nearDistance) {
    return float4(0.0, 0.0, 0.0, endpoint);
  }
  float3 rayDirectionView = nearOffset / nearDistance;
  float3 rayDirectionWorldRaw = (uniforms.viewToWorldMatrix * float4(rayDirectionView, 0.0)).xyz;
  float directionLengthSquared = dot(rayDirectionWorldRaw, rayDirectionWorldRaw);
  if (!all(isfinite(rayDirectionWorldRaw)) || !(directionLengthSquared > 1.0e-12)) {
    return float4(0.0, 0.0, 0.0, endpoint);
  }
  float3 rayDirectionWorld = rayDirectionWorldRaw * rsqrt(directionLengthSquared);
  float3 cameraRelative = voxel.cameraFractionAndMinTrans.xyz
    + (voxel.worldFromView * float4(cameraOriginView, 0.0)).xyz;
  float integrationStart = max(nearDistance, uniforms.integrationLimits.x);
  float integrationEnd = min(endpoint, uniforms.integrationLimits.z);
  if (!all(isfinite(cameraRelative)) || !isfinite(integrationStart)
      || !isfinite(integrationEnd) || integrationEnd <= integrationStart) {
    return float4(0.0, 0.0, 0.0, endpoint);
  }

  uint sampleCount = clamp(uint(uniforms.integrationLimits.w), 1u, 12u);
  uint totalUnionCount = 0u;
  float totalUnionLength = 0.0;
  thread uint sourceIndices[48];
  thread float sourceStarts[48];
  thread float sourceEnds[48];
  thread float intervalStarts[48];
  thread float intervalEnds[48];
  thread uint unionSampleCounts[48];
  bool invalidSelection = false;

  float segmentStart = integrationStart;
  bool completedTraversal = false;
  for (uint segmentIndex = 0u; segmentIndex < 64u; ++segmentIndex) {
    if (segmentStart >= integrationEnd) {
      completedTraversal = true;
      break;
    }
    float segmentEnd = godRayLocalNextGiBrickBoundary(
      batch, cameraRelative, rayDirectionWorld, segmentStart, integrationEnd
    );
    if (!isfinite(segmentEnd) || segmentEnd < segmentStart) {
      return float4(0.0, 0.0, 0.0, endpoint);
    }
    if (segmentEnd <= segmentStart + 1.0e-4) {
      if (segmentEnd > segmentStart && integrationEnd - segmentStart <= 1.0e-4
          && integrationEnd - segmentEnd <= 1.0e-4) {
        segmentStart = integrationEnd;
        completedTraversal = true;
        break;
      }
      if (!(segmentEnd > segmentStart)) return float4(0.0, 0.0, 0.0, endpoint);
      segmentStart = segmentEnd;
      continue;
    }
    GodRayLocalSegmentSummary summary = godRayLocalBuildSegmentIntervals(
      batch, cameraRelative, rayDirectionWorld, segmentStart, segmentEnd,
      sourcePoolCount, sourceIndices, sourceStarts, sourceEnds,
      intervalStarts, intervalEnds, unionSampleCounts,
      &invalidSelection
    );
    if (invalidSelection) return float4(0.0, 0.0, 0.0, endpoint);
    totalUnionCount += summary.unionCount;
    totalUnionLength += summary.unionLength;
    segmentStart = segmentEnd;
  }
  if (segmentStart >= integrationEnd) completedTraversal = true;
  if (!completedTraversal || totalUnionCount == 0u
      || !(totalUnionLength > 0.0) || !isfinite(totalUnionLength)) {
    return float4(0.0, 0.0, 0.0, endpoint);
  }

  uint boundedSampleCount = max(sampleCount, totalUnionCount);
  uint remainingExtraSamples = boundedSampleCount - totalUnionCount;
  float remainingUnionLength = totalUnionLength;
  float extinction = isfinite(uniforms.medium.x) ? max(uniforms.medium.x, 0.0) : 0.0;
  float scatteringAlbedo = isfinite(uniforms.medium.y)
    ? clamp(uniforms.medium.y, 0.0, 1.0) : 0.0;
  float scatteringCoefficient = extinction * scatteringAlbedo;
  float anisotropy = clamp(uniforms.medium.z, -0.85, 0.85);
  float3 radiance = float3(0.0);

  // Only the default isotropic, nonnegative medium admits this bound.
  const float budget = 0.0005;
  float remainingError = anisotropy == 0.0 && isfinite(uniforms.medium.w)
      && uniforms.medium.w > 0.0 ? budget : 0.0;

  segmentStart = integrationStart;
  completedTraversal = false;
  for (uint segmentIndex = 0u; segmentIndex < 64u; ++segmentIndex) {
    if (segmentStart >= integrationEnd) {
      completedTraversal = true;
      break;
    }
    float segmentEnd = godRayLocalNextGiBrickBoundary(
      batch, cameraRelative, rayDirectionWorld, segmentStart, integrationEnd
    );
    if (!isfinite(segmentEnd) || segmentEnd < segmentStart) {
      return float4(0.0, 0.0, 0.0, endpoint);
    }
    if (segmentEnd <= segmentStart + 1.0e-4) {
      if (segmentEnd > segmentStart && integrationEnd - segmentStart <= 1.0e-4
          && integrationEnd - segmentEnd <= 1.0e-4) {
        segmentStart = integrationEnd;
        completedTraversal = true;
        break;
      }
      if (!(segmentEnd > segmentStart)) return float4(0.0, 0.0, 0.0, endpoint);
      segmentStart = segmentEnd;
      continue;
    }
    GodRayLocalSegmentSummary summary = godRayLocalBuildSegmentIntervals(
      batch, cameraRelative, rayDirectionWorld, segmentStart, segmentEnd,
      sourcePoolCount, sourceIndices, sourceStarts, sourceEnds,
      intervalStarts, intervalEnds, unionSampleCounts,
      &invalidSelection
    );
    if (invalidSelection) return float4(0.0, 0.0, 0.0, endpoint);
    if (summary.unionCount > 0u) {
      uint localExtraSamples = 0u;
      if (remainingExtraSamples > 0u && remainingUnionLength > 0.0) {
        localExtraSamples = summary.unionLength >= remainingUnionLength - 1.0e-4
          ? remainingExtraSamples
          : min(remainingExtraSamples,
                uint(floor(float(remainingExtraSamples)
                    * summary.unionLength / remainingUnionLength)));
      }
      remainingExtraSamples -= localExtraSamples;
      remainingUnionLength = max(remainingUnionLength - summary.unionLength, 0.0);
      for (uint allocation = 0u; allocation < localExtraSamples; ++allocation) {
        uint widestIndex = 0u;
        float widestStep = (intervalEnds[0] - intervalStarts[0])
          / float(unionSampleCounts[0]);
        for (uint unionIndex = 1u; unionIndex < summary.unionCount; ++unionIndex) {
          float step = (intervalEnds[unionIndex] - intervalStarts[unionIndex])
            / float(unionSampleCounts[unionIndex]);
          if (step > widestStep) {
            widestIndex = unionIndex;
            widestStep = step;
          }
        }
        ++unionSampleCounts[widestIndex];
      }

      for (uint unionIndex = 0u; unionIndex < summary.unionCount; ++unionIndex) {
        float unionLength = intervalEnds[unionIndex] - intervalStarts[unionIndex];
        float stepLength = unionLength / float(unionSampleCounts[unionIndex]);
        for (uint sampleIndex = 0u; sampleIndex < unionSampleCounts[unionIndex]; ++sampleIndex) {
          float sampleDistance = intervalStarts[unionIndex]
            + (float(sampleIndex) + 0.5) * stepLength;
          float3 sampleRelative = cameraRelative + rayDirectionWorld * sampleDistance;
          float viewTransmittance = exp(-extinction * sampleDistance);
          for (uint candidateIndex = 0u; candidateIndex < summary.sourceCount; ++candidateIndex) {
            if (sampleDistance < sourceStarts[candidateIndex]
                || sampleDistance > sourceEnds[candidateIndex]) continue;
            GodRayLocalBatchSource source = batch.sources[sourceIndices[candidateIndex]];
            float3 toSource = source.sourcePositionAndRadius.xyz - sampleRelative;
            float sourceDistance = length(toSource);
            if (!(sourceDistance > 1.0e-4) || !isfinite(sourceDistance)
                || sourceDistance >= source.sourcePositionAndRadius.w) continue;
            float normalizedRange = sourceDistance / source.sourcePositionAndRadius.w;
            float rangeWeight = pow(max(1.0 - normalizedRange * normalizedRange, 0.0), 2.0);
            float pointAttenuation = rangeWeight / (1.0 + sourceDistance * sourceDistance);

            if (remainingError > 0.0 && source.sourceColorAndIntensity.w >= 0.0) {
              float3 sourceRgb = godRayLocalFiniteNonnegative(source.sourceColorAndIntensity.rgb);
              float peak = max(sourceRgb.x, max(sourceRgb.y, sourceRgb.z));
              float sourceDepth = extinction * sourceDistance;
              // 1/(1+x+x*x/2) bounds exp(-x) for nonnegative x.
              // 0.08 rounds the isotropic phase up from 1/(4*pi).
              float upper = 0.08 * peak * source.sourceColorAndIntensity.w
                * scatteringCoefficient * uniforms.medium.w * pointAttenuation
                * viewTransmittance * stepLength
                / (1.0 + sourceDepth * (1.0 + 0.5 * sourceDepth));
              upper = upper * 1.0001 + 1.0e-9;
              if (isfinite(upper) && upper > 0.0 && upper <= remainingError) {
                remainingError -= upper;
                continue;
              }
            }
            float visibility = godRayLocalVoxelVisibility(
              sampleRelative, source.sourcePositionAndRadius.xyz,
              (source.generationAndEmitter & 0x8000000000000000ul) != 0ul, voxel, uniforms,
              occupancy0, occupancy1, occupancy2,
              optical0, optical1, optical2,
              metadata0, metadata1, metadata2);
            if (visibility <= 0.0) continue;
            float3 lightToEye = toSource / sourceDistance;
            float cosineTheta = clamp(dot(lightToEye, rayDirectionWorld), -1.0, 1.0);
            float phaseDenominator = max(1.0 + anisotropy * anisotropy
              - 2.0 * anisotropy * cosineTheta, 1.0e-3);
            float phase = (1.0 - anisotropy * anisotropy)
              / (12.5663706144 * pow(phaseDenominator, 1.5));
            float sourcePathTransmittance = exp(-extinction * sourceDistance);
            radiance += godRayLocalFiniteNonnegative(source.sourceColorAndIntensity.rgb)
              * (source.sourceColorAndIntensity.w * scatteringCoefficient * uniforms.medium.w * phase
                 * pointAttenuation * visibility * viewTransmittance
                 * sourcePathTransmittance * stepLength);
          }
        }
      }
    }
    segmentStart = segmentEnd;
  }
  if (segmentStart >= integrationEnd) completedTraversal = true;
  if (!completedTraversal) return float4(0.0, 0.0, 0.0, endpoint);
  return float4(godRayLocalFiniteNonnegative(radiance), endpoint);
}

fragment float4 metallum_god_ray_local_integrate_fs(
  HdrVertexOut in [[stage_in]],
  depth2d<float> sceneDepth [[texture(0)]],
  texture2d<uint, access::read> reducedDepth [[texture(1)]],
  constant GodRayLocalPrototypeUniforms& uniforms [[buffer(0)]],
  constant GodRayLocalVoxelParams& voxel [[buffer(16)]],
  device const uint* occupancy0 [[buffer(17)]],
  device const uint* occupancy1 [[buffer(18)]],
  device const uint* occupancy2 [[buffer(19)]],
  device const uint* optical0 [[buffer(20)]],
  device const uint* optical1 [[buffer(21)]],
  device const uint* optical2 [[buffer(22)]],
  device const uint4* metadata0 [[buffer(23)]],
  device const uint4* metadata1 [[buffer(24)]],
  device const uint4* metadata2 [[buffer(25)]]
) {
  return godRayLocalIntegrateSample(
    uint2(in.position.xy), false, sceneDepth, reducedDepth, uniforms, voxel,
    occupancy0, occupancy1, occupancy2, optical0, optical1, optical2,
    metadata0, metadata1, metadata2);
}

fragment float4 metallum_god_ray_local_edge_integrate_fs(
  HdrVertexOut in [[stage_in]],
  depth2d<float> sceneDepth [[texture(0)]],
  texture2d<uint, access::read> reducedDepth [[texture(1)]],
  constant GodRayLocalPrototypeUniforms& uniforms [[buffer(0)]],
  constant GodRayLocalVoxelParams& voxel [[buffer(16)]],
  device const uint* occupancy0 [[buffer(17)]],
  device const uint* occupancy1 [[buffer(18)]],
  device const uint* occupancy2 [[buffer(19)]],
  device const uint* optical0 [[buffer(20)]],
  device const uint* optical1 [[buffer(21)]],
  device const uint* optical2 [[buffer(22)]],
  device const uint4* metadata0 [[buffer(23)]],
  device const uint4* metadata1 [[buffer(24)]],
  device const uint4* metadata2 [[buffer(25)]]
) {
  return godRayLocalIntegrateSample(
    uint2(in.position.xy), true, sceneDepth, reducedDepth, uniforms, voxel,
    occupancy0, occupancy1, occupancy2, optical0, optical1, optical2,
    metadata0, metadata1, metadata2);
}

fragment float4 metallum_god_ray_local_multi_integrate_fs(
  HdrVertexOut in [[stage_in]],
  depth2d<float> sceneDepth [[texture(0)]],
  texture2d<uint, access::read> reducedDepth [[texture(1)]],
  constant GodRayLocalPrototypeUniforms& uniforms [[buffer(0)]],
  constant GodRayLocalVoxelParams& voxel [[buffer(16)]],
  device const uint* occupancy0 [[buffer(17)]],
  device const uint* occupancy1 [[buffer(18)]],
  device const uint* occupancy2 [[buffer(19)]],
  device const uint* optical0 [[buffer(20)]],
  device const uint* optical1 [[buffer(21)]],
  device const uint* optical2 [[buffer(22)]],
  device const uint4* metadata0 [[buffer(23)]],
  device const uint4* metadata1 [[buffer(24)]],
  device const uint4* metadata2 [[buffer(25)]],
  device const GodRayLocalBatchParams& batch [[buffer(26)]]
) {
  return godRayLocalIntegrateBatchSample(
    uint2(in.position.xy), false, sceneDepth, reducedDepth, uniforms, batch, voxel,
    occupancy0, occupancy1, occupancy2, optical0, optical1, optical2,
    metadata0, metadata1, metadata2);
}

fragment float4 metallum_god_ray_local_multi_edge_integrate_fs(
  HdrVertexOut in [[stage_in]],
  depth2d<float> sceneDepth [[texture(0)]],
  texture2d<uint, access::read> reducedDepth [[texture(1)]],
  constant GodRayLocalPrototypeUniforms& uniforms [[buffer(0)]],
  constant GodRayLocalVoxelParams& voxel [[buffer(16)]],
  device const uint* occupancy0 [[buffer(17)]],
  device const uint* occupancy1 [[buffer(18)]],
  device const uint* occupancy2 [[buffer(19)]],
  device const uint* optical0 [[buffer(20)]],
  device const uint* optical1 [[buffer(21)]],
  device const uint* optical2 [[buffer(22)]],
  device const uint4* metadata0 [[buffer(23)]],
  device const uint4* metadata1 [[buffer(24)]],
  device const uint4* metadata2 [[buffer(25)]],
  device const GodRayLocalBatchParams& batch [[buffer(26)]]
) {
  return godRayLocalIntegrateBatchSample(
    uint2(in.position.xy), true, sceneDepth, reducedDepth, uniforms, batch, voxel,
    occupancy0, occupancy1, occupancy2, optical0, optical1, optical2,
    metadata0, metadata1, metadata2);
}

static inline bool godRayLocalPreferFarSideCandidate(
  float nearEndpoint,
  float farEndpoint,
  float fullResolutionEndpoint
) {
  return isfinite(nearEndpoint) && isfinite(farEndpoint) && isfinite(fullResolutionEndpoint)
    && abs(farEndpoint - fullResolutionEndpoint) < abs(nearEndpoint - fullResolutionEndpoint);
}

struct GodRayLocalFilteredRadiance {
  float4 nearRadiance [[color(0)]];
  float4 farRadiance [[color(1)]];
};

static inline void godRayLocalAccumulateRadianceNeighbor(
  float4 nearSample,
  float4 farSample,
  float2 sampleDepth,
  float receiverDepth,
  float receiverEndpoint,
  float spatialWeight,
  thread float4& sum
) {
  // A valid filtered layer must still end at or before its center texel's
  // surface. The full-resolution composite uses that same depth witness.
  if (sampleDepth.y < receiverDepth) return;
  float4 sample = nearSample;
  if (farSample.a > 0.0 && sampleDepth.x >= receiverDepth
      && godRayLocalPreferFarSideCandidate(nearSample.a, farSample.a, receiverEndpoint)) {
    sample = farSample;
  }
  float depthRange = max(1.5, receiverEndpoint * 0.08);
  float weight = spatialWeight * saturate(1.0 - abs(sample.a - receiverEndpoint) / depthRange);
  sum += float4(sample.rgb * weight, weight);
}

fragment GodRayLocalFilteredRadiance metallum_god_ray_local_filter_fs(
  HdrVertexOut in [[stage_in]],
  texture2d<float> nearRadiance [[texture(0)]],
  texture2d<float> farRadiance [[texture(1)]],
  texture2d<uint, access::read> reducedDepth [[texture(2)]]
) {
  int2 limit = int2(nearRadiance.get_width(), nearRadiance.get_height()) - 1;
  int2 center = clamp(int2(in.position.xy), int2(0), limit);
  float4 nearCenter = nearRadiance.read(uint2(center));
  float4 farCenter = farRadiance.read(uint2(center));
  if (!(nearCenter.a > 0.0)) return {float4(0.0), float4(0.0)};

  uint4 centerWitness = reducedDepth.read(uint2(center));
  // A verified surface uses center-ray reconstruction at full resolution.
  if (godRayLocalDepthHasPlane(centerWitness)) return {nearCenter, float4(0.0)};
  float2 centerDepth = as_type<float2>(centerWitness.xy);
  float4 nearSum = float4(nearCenter.rgb, 1.0) * 4.0;
  float4 farSum = float4(farCenter.rgb, 1.0) * 4.0;
  for (int y = -1; y <= 1; ++y) {
    for (int x = -1; x <= 1; ++x) {
      if (x == 0 && y == 0) continue;
      uint2 tap = uint2(clamp(center + int2(x, y), int2(0), limit));
      float4 nearSample = nearRadiance.read(tap);
      if (!(nearSample.a > 0.0)) continue;
      uint4 witness = reducedDepth.read(tap);
      bool planar = godRayLocalDepthHasPlane(witness);
      float4 farSample = planar ? float4(0.0) : farRadiance.read(tap);
      float2 sampleDepth = planar ? float2(0.0, as_type<float>(witness.x)) : as_type<float2>(witness.xy);
      float spatialWeight = x == 0 || y == 0 ? 2.0 : 1.0;
      godRayLocalAccumulateRadianceNeighbor(
        nearSample, farSample, sampleDepth, centerDepth.y, nearCenter.a, spatialWeight, nearSum
      );
      if (farCenter.a > 0.0) {
        godRayLocalAccumulateRadianceNeighbor(
          nearSample, farSample, sampleDepth, centerDepth.x, farCenter.a, spatialWeight, farSum
        );
      }
    }
  }
  return {
    float4(godRayLocalFiniteNonnegative(nearSum.rgb / nearSum.a), nearCenter.a),
    farCenter.a > 0.0
      ? float4(godRayLocalFiniteNonnegative(farSum.rgb / farSum.a), farCenter.a)
      : float4(0.0)
  };
}

fragment float4 metallum_god_ray_local_composite_fs(
  HdrVertexOut in [[stage_in]],
  texture2d<float> lowResolutionRadiance [[texture(0)]],
  depth2d<float> worldDepth [[texture(1)]],
  depth2d<float> foregroundDepth [[texture(2)]],
  texture2d<float> farSideRadiance [[texture(3)]],
  texture2d<uint, access::read> reducedDepth [[texture(4)]],
  constant GodRayLocalPrototypeUniforms& uniforms [[buffer(0)]]
) {
  uint2 sourceSize = max(uniforms.sourceAndTargetSize.xy, uint2(1u));
  uint2 lowSize = max(uniforms.sourceAndTargetSize.zw, uint2(1u));
  // Convert this world/depth-only pass from fullscreen NDC UVs to Metal's top-origin texture rows.
  // It never samples the seeded SDR GUI or changes final presentation/UI orientation.
  float2 uv = float2(in.uv.x, 1.0 - in.uv.y);
  uint2 depthCoord = min(uint2(uv * float2(sourceSize)), sourceSize - 1u);
  float rawDepth = worldDepth.read(depthCoord);
  float rawForegroundDepth = foregroundDepth.read(depthCoord);
  if (godRayLocalForegroundOccludes(rawDepth, rawForegroundDepth)) return float4(0.0);
  float3 cameraOriginView;
  if (!godRayLocalCameraOriginView(uniforms, cameraOriginView)) return float4(0.0);
  float endpoint;
  if (!godRayLocalEndpoint(rawDepth, (float2(depthCoord) + 0.5) / float2(sourceSize),
                           cameraOriginView, uniforms, endpoint)) return float4(0.0);
  float2 lowPosition = uv * float2(lowSize) - 0.5;
  int2 lowBase = int2(floor(lowPosition));
  float2 fraction = fract(lowPosition);
  float depthRange = max(0.75, endpoint * 0.02);
  bool opaqueDepth = rawDepth > 1.0e-7;
  float2 footprint = float2(sourceSize) / float2(lowSize);
  // Invert the reduction's floor partitions with a half-unit bias. The
  // owner supplies the current pixel's verified surface, even near a crease.
  uint2 owningTile = min(uint2(((float2(depthCoord) + 1.0) * float2(lowSize) - 0.5)
                              / float2(sourceSize)), lowSize - 1u);
  float4 owningSample = opaqueDepth ? lowResolutionRadiance.read(owningTile) : float4(0.0);
  uint4 owningWitness = owningSample.a > 0.0 ? reducedDepth.read(owningTile) : uint4(0u);
  bool planarOwner = godRayLocalDepthHasPlane(owningWitness);
  float2 owningSlope = as_type<float2>(owningWitness.yz);
  float3 weightedRadiance = float3(0.0);
  float weightSum = 0.0;
  for (uint y = 0u; y < 2u; ++y) {
    for (uint x = 0u; x < 2u; ++x) {
      uint2 tap = uint2(clamp(lowBase + int2(x, y), int2(0), int2(lowSize) - 1));
      bool owningTap = opaqueDepth && all(tap == owningTile);
      float4 sample = owningTap ? owningSample : lowResolutionRadiance.read(tap);
      if (!(sample.a > 0.0)) continue; // Positive alpha marks a populated depth interval.
      bool allowFar = true;
      bool samePlane = false;
      if (opaqueDepth) {
        uint4 witness = owningTap ? owningWitness : reducedDepth.read(tap);
        if (godRayLocalDepthHasPlane(witness)) {
          allowFar = false;
          float centerDepth = as_type<float>(witness.x);
          float2 slope = as_type<float2>(witness.yz);
          float2 offset = float2(depthCoord) - float2(godRayLocalDepthPlaneCenter(witness));
          float predicted = centerDepth + dot(slope, offset);
          float slopeError = dot(abs(owningSlope - slope), footprint);
          float allowedError = godRayLocalDepthPlaneTolerance(predicted, rawDepth);
          samePlane = planarOwner && abs(predicted - rawDepth) + slopeError <= allowedError;
          // Interpolate first-surface rays on one plane. At a discontinuity
          // the center ray must still end at or before this pixel's surface.
          if (!samePlane && centerDepth < rawDepth) continue;
        } else {
          float2 tileDepth = as_type<float2>(witness.xy);
          if (tileDepth.y < rawDepth) continue;
          allowFar = tileDepth.x >= rawDepth;
        }
      }
      // A mixed owning footprint can contain a foreground edge and a sloped
      // background. Reconstruct the integral up to this pixel's endpoint from
      // the two endpoint witnesses instead of spreading the short foreground
      // ray over the entire background side of the tile. At either witness the
      // result is exact; between them this is an approximation of the integral.
      // Keep other tiles on the conservative depth test below so a neighboring
      // background ray cannot be pulled across an opaque silhouette.
      bool reconstructedOwner = false;
      if (owningTap && !planarOwner) {
        float4 farSample = farSideRadiance.read(tap);
        float interval = farSample.a - sample.a;
        if (sample.a > 0.0 && interval > 1.0e-4
            && endpoint >= sample.a && endpoint <= farSample.a) {
          float portion = saturate((endpoint - sample.a) / interval);
          sample = float4(mix(sample.rgb, farSample.rgb, portion), endpoint);
          reconstructedOwner = true;
        }
      }
      if (allowFar && !reconstructedOwner) {
        float4 farSample = farSideRadiance.read(tap);
        if (farSample.a > 0.0 && godRayLocalPreferFarSideCandidate(sample.a, farSample.a, endpoint)) {
          sample = farSample;
        }
      }
      float2 axisWeight = mix(1.0 - fraction, fraction, float2(float(x), float(y)));
      float depthWeight = samePlane ? 1.0 : exp(-abs(sample.a - endpoint) / depthRange);
      float weight = axisWeight.x * axisWeight.y * depthWeight;
      weightedRadiance += sample.rgb * weight;
      weightSum += weight;
    }
  }
  float3 result = weightSum > 0.0 ? weightedRadiance / weightSum : float3(0.0);
  return float4(godRayLocalFiniteNonnegative(result), 0.0);
}

struct GodRayTemporalReactiveParams {
  uint4 activeAndPreviousExtent; // current render extent, previous render extent
  uint4 physicalExtentAndFlags;  // history extent, previous valid, current valid/force-reactive flags
  float4 jitterCurrentPrevious;
};

struct GodRayTemporalReactiveOutput {
  float reactive [[color(0)]];
  float currentOnly [[color(1)]];
};

static inline float godRayTemporalReprojectPreviousMask(
  uint2 pixel,
  texture2d<float, access::read> motionTexture,
  texture2d<float, access::read> previousRayMask,
  constant GodRayTemporalReactiveParams& params
) {
  uint2 activeSize = max(params.activeAndPreviousExtent.xy, uint2(1u));
  uint2 previousActiveSize = max(params.activeAndPreviousExtent.zw, uint2(1u));
  uint2 physicalSize = max(params.physicalExtentAndFlags.xy, uint2(1u));
  if (params.physicalExtentAndFlags.z == 0u || any(pixel >= activeSize)) return 0.0;
  float2 motion = motionTexture.read(pixel).xy;
  if (!all(isfinite(motion))) return 0.0;
  // Motion is previous-minus-current in unjittered render pixels. Map its
  // displacement through the previous/current DRS ratio, then restore the
  // two raster jitter offsets before looking up the previous mask.
  float2 previousPosition = ((float2(pixel) + 0.5 + motion + params.jitterCurrentPrevious.xy)
      / float2(activeSize)) * float2(previousActiveSize)
      - params.jitterCurrentPrevious.zw - 0.5;
  if (any(previousPosition < -1.0)
      || previousPosition.x >= float(previousActiveSize.x)
      || previousPosition.y >= float(previousActiveSize.y)) return 0.0;
  // A fractional reprojection can sample four prior history pixels. Treat the
  // union as reactive so a disappearing shaft cannot leave a subpixel fringe.
  int2 base = int2(floor(previousPosition));
  int2 last = int2(min(previousActiveSize, physicalSize)) - 1;
  float result = 0.0;
  for (int y = 0; y < 2; ++y) {
    for (int x = 0; x < 2; ++x) {
      uint2 tap = uint2(clamp(base + int2(x, y), int2(0), last));
      result = max(result, previousRayMask.read(tap).x);
    }
  }
  return result;
}

static inline float godRayTemporalCurrentMask(
  uint2 pixel,
  texture2d<float, access::read> currentNearRadiance,
  texture2d<float, access::read> currentFarRadiance,
  depth2d<float> worldDepth,
  depth2d<float> foregroundDepth,
  constant GodRayTemporalReactiveParams& params
) {
  uint2 activeSize = max(params.activeAndPreviousExtent.xy, uint2(1u));
  if (any(pixel >= activeSize)) return 0.0;
  float world = worldDepth.read(pixel);
  float foreground = foregroundDepth.read(pixel);
  if (godRayLocalForegroundOccludes(world, foreground)) return 0.0;
  uint2 lowSize = uint2(currentNearRadiance.get_width(), currentNearRadiance.get_height());
  float2 lowPosition = (float2(pixel) + 0.5) / float2(activeSize) * float2(lowSize) - 0.5;
  int2 lowBase = int2(floor(lowPosition));
  for (uint y = 0u; y < 2u; ++y) {
    for (uint x = 0u; x < 2u; ++x) {
      uint2 tap = uint2(clamp(lowBase + int2(x, y), int2(0), int2(lowSize) - 1));
      float4 nearRay = currentNearRadiance.read(tap);
      float4 farRay = currentFarRadiance.read(tap);
      bool nearVisible = all(isfinite(nearRay)) && nearRay.a > 0.0
          && max(nearRay.r, max(nearRay.g, nearRay.b)) > 0.0;
      bool farVisible = all(isfinite(farRay)) && farRay.a > 0.0
          && max(farRay.r, max(farRay.g, farRay.b)) > 0.0;
      if (nearVisible || farVisible) return 1.0;
    }
  }
  return 0.0;
}

fragment GodRayTemporalReactiveOutput metallum_god_ray_local_temporal_reactive_current_fs(
  HdrVertexOut in [[stage_in]],
  texture2d<float, access::read> motionTexture [[texture(0)]],
  texture2d<float, access::read> previousRayMask [[texture(1)]],
  texture2d<float, access::read> currentNearRadiance [[texture(2)]],
  texture2d<float, access::read> currentFarRadiance [[texture(3)]],
  depth2d<float> worldDepth [[texture(4)]],
  depth2d<float> foregroundDepth [[texture(5)]],
  constant GodRayTemporalReactiveParams& params [[buffer(1)]]
) {
  uint2 pixel = uint2(in.position.xy);
  uint2 activeSize = max(params.activeAndPreviousExtent.xy, uint2(1u));
  float currentMask = godRayTemporalCurrentMask(
      pixel, currentNearRadiance, currentFarRadiance, worldDepth, foregroundDepth, params);
  float previousMask = godRayTemporalReprojectPreviousMask(pixel, motionTexture, previousRayMask, params);
  bool forceReactive = (params.physicalExtentAndFlags.w & 2u) != 0u;
  GodRayTemporalReactiveOutput output;
  output.reactive = max(max(currentMask, previousMask), forceReactive && all(pixel < activeSize) ? 1.0 : 0.0);
  output.currentOnly = currentMask;
  return output;
}

fragment GodRayTemporalReactiveOutput metallum_god_ray_local_temporal_reactive_history_fs(
  HdrVertexOut in [[stage_in]],
  texture2d<float, access::read> motionTexture [[texture(0)]],
  texture2d<float, access::read> previousRayMask [[texture(1)]],
  constant GodRayTemporalReactiveParams& params [[buffer(1)]]
) {
  uint2 pixel = uint2(in.position.xy);
  uint2 activeSize = max(params.activeAndPreviousExtent.xy, uint2(1u));
  float previousMask = godRayTemporalReprojectPreviousMask(pixel, motionTexture, previousRayMask, params);
  bool forceReactive = (params.physicalExtentAndFlags.w & 2u) != 0u;
  GodRayTemporalReactiveOutput output;
  output.reactive = max(previousMask, forceReactive && all(pixel < activeSize) ? 1.0 : 0.0);
  output.currentOnly = 0.0;
  return output;
}

// The copied area is in top-left pixel coordinates. Per-instance endpoints are
// projected with the same jitter and reversed depth used to draw terrain.
struct HeatPlume {
  float4 bottom;
  float4 top;
  float4 phaseSeedAmplitudeOpacity;
};
struct HeatPacket {
  float4 rectangle;
  HeatPlume plumes[128];
};
struct HeatVertex {
  float4 position [[position]];
  float2 local;
  float4 parameters [[flat]];
};

vertex HeatVertex metallum_heat_haze_vs(uint id [[vertex_id]], uint instance [[instance_id]],
                                      constant HeatPacket& packet [[buffer(0)]]) {
  constexpr float2 corners[] = {
    float2(-1,0), float2(1,0), float2(-1,1),
    float2(-1,1), float2(1,0), float2(1,1)
  };
  float2 local = corners[id];
  HeatPlume plume = packet.plumes[instance];
  float4 p = mix(plume.bottom, plume.top, local.y);
  HeatVertex out;
  out.position = float4(p.x + local.x * p.w, -p.y, p.z, 1.0f);
  out.local = local;
  out.parameters = plume.phaseSeedAmplitudeOpacity;
  return out;
}

fragment float4 metallum_heat_haze_fs(HeatVertex in [[stage_in]],
                                      constant HeatPacket& packet [[buffer(0)]],
                                      texture2d<float> scene [[texture(0)]],
                                      depth2d<float> depth [[texture(1)]]) {
  float2 pixel = in.position.xy;
  float z = depth.read(uint2(pixel));
  // Fade at the contact with the emitting block and hard-reject foreground.
  float clearance = in.position.z - z;
  if (!(clearance > 0.0f)) discard_fragment();
  float2 q = in.local;
  float height = smoothstep(0.0f, 0.22f, q.y) * (1.0f - smoothstep(0.45f, 1.0f, q.y));
  float side = 1.0f - smoothstep(0.12f, 1.0f, abs(q.x));
  float opacity = height * side * in.parameters.w * smoothstep(0.0f, 0.08f * in.position.z, clearance);
  if (opacity < 0.002f) discard_fragment();

  // Different integer phase rates loop seamlessly over 64 s. Rising eddies
  // displace background detail mostly sideways without tinting the scene.
  float t = in.parameters.x * 6.2831853f;
  float seed = in.parameters.y * 6.2831853f;
  float curl = sin(6.3f * q.y + 2.8f * q.x - 21.0f * t + seed);
  float2 bend = float2(
      0.64f * sin(14.0f * q.y + 4.0f * q.x - 46.0f * t + 2.3f * curl + seed)
    + 0.36f * sin(23.0f * q.y - 7.0f * q.x - 77.0f * t - 1.6f * curl),
      0.32f * sin(10.0f * q.x + 9.0f * q.y - 33.0f * t + 1.7f * curl + seed));
  float2 sampleAt = clamp(pixel + bend * in.parameters.z, packet.rectangle.xy + 0.5f,
                         packet.rectangle.zw - 0.5f);
  // Check the entire bilinear footprint. A displaced tap must never pull
  // foreground silhouettes into the heat behind them.
  uint2 a = uint2(sampleAt - 0.5f);
  uint2 b = min(a + 1u, uint2(packet.rectangle.zw) - 1u);
  float nearest = max(max(depth.read(a), depth.read(b)),
                      max(depth.read(uint2(a.x,b.y)), depth.read(uint2(b.x,a.y))));
  if (nearest >= in.position.z) discard_fragment();
  constexpr sampler linearPixel(coord::pixel, address::clamp_to_edge, filter::linear);
  return float4(scene.sample(linearPixel, sampleAt - packet.rectangle.xy).rgb, opacity);
}
