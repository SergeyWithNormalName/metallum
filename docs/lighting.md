# Lighting

Metallum keeps display/HDR policy separate from the Advanced lighting model.
The active renderer generation and telemetry identify which model was actually
admitted; benchmark results are invalid if an intended Advanced route silently
falls back.

## Data flow

1. Sodium chunk work extracts static emissive blocks into
   `AdvancedLightRegistry` candidates.
2. Bounded dynamic collectors add supported moving/held sources.
3. The render thread snapshots a bounded light set, uploads it and builds
   camera-frustum clusters on the GPU.
4. Advanced material shaders evaluate only the lights listed for a fragment's
   cluster, then combine that direct contribution with the existing world
   lighting contract.

The current hard limits live in `AdvancedLightRegistry`: 8,192 resident
sections, 512 dynamic lights and 4,096 frame lights. The shader-side cluster
cap is 256 lights. `AdvancedLightingLayout` owns the GPU candidate and per-cluster caps.

## Lava and fog

`AdvancedLightingGpuResources` rolls off the direct energy above one
level-15 lava cell. Nether lava reaches at most 14 blocks. Overworld pools
keep their radius, a warmer red tint and more of the merged energy.
`MinecraftLightPolicy` identifies lava by the combination of an emissive
fluid and the vanilla molten palette. Update that contract if fluid
classification changes. The direct upload keeps the source snapshot and
GI inputs intact. Surface brightness is a separate [HDR policy](HDR.md).

`AtmosphereStylePolicy` uses the blended air fog color at the camera,
keeps more haze in the soul valley and widens the daylight distance fade.
Blindness, darkness, boss and fluid fog bypass the Nether adjustment.
Native terrain eases the render-distance factor independently of medium fog.

## Presets and publication

The selectable presets are Low, Medium, High and Ultra. `GraphicsPreset` applies the
lighting budget together with GI, reflection coverage, God Rays and dynamic
shadows. See [Visual styles and settings](VISUAL_STYLES.md) for their mapping.

Preserve stable source IDs and world, section and generation identity when
publishing lights and L6 descriptors. Keep a light-only update on the light
publication path when the geometry, material and visibility still match.
`cluster_index_capacity_drops` measures saturated index capacity. Keep that
counter visible when comparing the same dense workloads.

A committed edit between two non-emitting blocks still records an override
and advances the mutation epoch. Keep it until a sufficiently new mesh
arrives. This prevents an older worker from restoring a removed source.
When that slot also has no resident light, reuse the static emitter epoch
for GI. Geometry and shadow invalidation still run. The overload without
previous emission evidence conservatively handles a possible removal.
See `testNonEmittingEditsKeepStaticSources` in `advancedLightRegistryUnitTest`.

See [Shadows](shadows.md) and [Benchmarking](BENCHMARKING.md).
