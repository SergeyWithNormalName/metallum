# Upscaling and dynamic resolution

**Upscaling** selects Off, Spatial or Temporal. Only one scaler owns the world
resolve. **Target Output Resolution** caps the height of the upscaled world
while preserving the framebuffer aspect ratio. The internal Apple FI diagnostic uses
that size for linked Temporal interpolation. Spatial diagnostics interpolate
at render size before resolving to the selected output.
**Minimum Dynamic Resolution** sets the lower bound for the world render
size as a percentage of the world output dimensions.

The two quick options are **Graphics Quality** and **Style**. Choosing a tier
sets its adaptive scaler and automatic minimum. It preserves output resolution,
target FPS, the separate FPS limit and visual style. Changing the scaler or
minimum in the detailed settings switches the quality label to Custom.
Opening the screen leaves existing configurations untouched. The legacy
profile names are retained on disk for compatibility.

## Scale policy

| Quality | Internal profile | Scaler | Initial scale | Adaptive range |
| --- | --- | --- | --- | --- |
| Low | NO_GENERATION | Spatial | 50% | 40–100% |
| Medium, High, Ultra | BALANCE | Temporal | 50% | 40–75%, or 50–75% without 40% support |

These percentages apply to both dimensions of the world output. The UI uses
the native framebuffer. Manual Temporal minimums are clamped to 50–75%.
The quality tiers use real frames without frame interpolation.

During ordinary play the controller compares real render cadence with the
target and checks smoothed GPU time. A presented buffer may overlap other
frames, so its elapsed duration alone can underestimate throughput. A sustained
surplus allows a five percentage point increase. Below target, GPU pressure
allows faster reduction. After a failed increase the controller delays retries.
The MetalFX FPS limit is optional. When disabled, the vanilla cap can lower
the effective target. Benchmark and FI overrides keep their own timing policy.

Fixed Temporal presets remain available to persisted settings and validation
overrides. Quality uses 75% of the output width and height, Performance 50%,
and Ultra Performance 40% on a supported device. A benchmark override has its
own lifetime and leaves the user's saved settings intact.

## Temporal frame path

World color and reverse-Z depth originate at the render extent. Before the UI
reuses depth, `MetalDevice` prepares motion, reactive and disocclusion inputs.
Dynamic Temporal uses display-sized private MetalFX inputs with an active
content rectangle. GPU copies populate that rectangle and maintain previous
depth. [Distant Horizons](DISTANT_HORIZONS.md#temporal-motion) supplies a
separate depth input for the camera motion calculation only. MetalFX resolves
directly to display size, then HDR/UI composition consumes that output. The jitter phase count follows the actual render-to-output
ratio and the scaler receives pixel-space jitter.

Terrain tile lighting uses the exact scene extent for color, depth and
memoryless receiver planes. The R8 reactive mask may be larger in either
dimension, provided it covers the scene. The pass writes the active rectangle
at the origin. Check compatibility before selecting tile shaders so an
incompatible group can use ordinary terrain lighting. `terrainVertexValidation`
checks the resolved color, depth and mask at fixed and dynamic scales.

A render-extent change alone preserves the frame history and FI coordinator
when both frames use Dynamic Temporal with the same display extent and
generation contract. See `FrameState.transitionResetReasons` and the
`renderScaleOnly` branch in `MetalDevice`. Fixed-scale changes, a new
generation, world changes, camera cuts and output transitions can reset
history. Camera-relative motion
subtracts absolute camera coordinates in double precision before passing
their delta to the shader. Keep this order at large world coordinates.
Resize can recreate Minecraft world targets and produce an isolated long frame,
even when the MetalFX workspace is reused. Runtime scaler failure falls back
to the native world path.

`temporalScalingUnitTest`, `drsScalingUnitTest`, `temporalScalingValidation`
and `temporalDiagnosticRuntimeValidation` exercise policy and native
resource contracts. Compare real transitions at the intended display and render
extents when validating pacing changes. See [Benchmarking](BENCHMARKING.md)
and [Presentation pacing](promotion-frame-scheduler.md).
