# Source and compatibility decisions

Use the current main branch and the pins in [the build guide](../README.md#build).
The identifiers below explain source choices when comparing older patches.
They are historical reference points, not build targets.

## Shadows and roughness

The October 2026 selection was the source of comparison JAR
`faee94e383674f84ce054e71e58b71884fb0d29704afa40d33180156d185d6b6`.
It retained the a169 roughness and then-current Geometry default, plus the v7
voxel shadow implementation. The cumulative v7→v8 shadow-correctness patch
was deliberately excluded. Do not restore whole v7 files over `MetalDevice`,
`LocalVoxelShadowGpuResources` or `build.gradle`. Older GI R5 and entity
experiments require their own review. Later main changes to presets, live
GI and rendering take precedence.

The original Swift comparison isolated a 48-byte layout shift to the length
of the absolute output path in Mach-O `LC_ID_DYLIB`. Matching the path length
yielded identical contents in all 33 sections in that build. For a new
mismatch compare inputs, load commands, sections and unpacked JAR entries.
Rebuild the Metal library and native code together. Never substitute a stale
dylib or skip `linkMacBuiltinMetallib` to match an old archive.

## Reflections

The October range decision kept full source detail across a 128-block-wide
field, half extent 4 sections, with the far proxy off. Respect a saved OFF.
R7 simplification and R11 proxy remain outside the selected path. R8, R9,
R10, R12 and capture-only material time overrides were excluded. Range is a
quality choice. See [reflection settings and coverage](REFLECTIONS_RANGE.md)
for the current controls.

## Historical evidence

Commit IDs in older reports refer to development history. Use the
[documentation map](README.md) for current commands and the
[decision log](../OptimizationHistory.md) for selected measurements.
