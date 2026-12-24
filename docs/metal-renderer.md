# Native Metal renderer

`MetalDevice` owns render generations and feature admission.
`MetalCommandEncoder` sequences Java-side submissions and uses three in-flight
slots. `MetalDestructionQueue` defers resource release until the relevant
submission completes. Reuse packet and upload rings and `DynamicBackingPool`
for transient data. See [Memory and resource lifetime](memory.md).

## Native artifacts and pipelines

Gradle builds the Swift dylib and the built-in Metal library. The runtime
bridge loads the packaged `libmetallum.dylib`; packaged terrain pipeline
functions come from `metallum.metallib`. [Terrain shader ABI](terrain-shader-abi.md)
describes terrain specialization and preflight.

## Presentation

World color, world depth and display UI have separate contracts. HDR can use
an extended-linear `RGBA16Float` layer with an SDR UI composed at presentation.
MetalFX uses GPU-private staging and history where required. See
[HDR](HDR.md) and [Temporal upscaling](TEMPORAL_UPSCALING_DRS.md).

Ordinary submission is render-thread owned. The native
[ProMotion scheduler](promotion-frame-scheduler.md) coordinates drawable timing
and tracks actual `presentedTime`. Frame Interpolation queues an optional
generated drawable before its corresponding real drawable and retains a
real-only path when a generated frame misses admission or its deadline.
