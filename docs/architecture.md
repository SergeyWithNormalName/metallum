# Metallum architecture

`PreferredGraphicsApiMixin` registers the Metal backend. `MetalBackend` attaches a
`CAMetalLayer` to the GLFW/Cocoa window. `MetalDevice` owns renderer-generation
admission and the frame lifecycle. Sodium workers produce mesh, lighting and
reflection data for publication on the render thread.

## Java, Swift and Metal

See the [native code map](NATIVE_MAP.md) for file ownership and the
interpolation lifecycle. Locate a binding with `scripts/agent.py native <symbol>`.

`MetalNativeBridge` loads the packaged `libmetallum.dylib` and binds Swift
`@_cdecl` exports through Project Panama. Review Java layout, Swift reader and
MSL consumer together when changing any fixed-width packet. `FrameStateAbi`
and `FrameGraphAbi` have versioned contracts. Update validation for sizes,
offsets and compatible feature masks alongside ABI changes.

The bridge selects either a critical Panama downcall or the default linker
policy. Keep blocking work and JVM callbacks out of critical downcalls. Metal
resource creation and renderer command submission stay on the render thread.
Frame Interpolation has a dedicated native presentation worker for admitted
generated/real pairs.

## Frame lifecycle

1. Minecraft renders world color and depth at the active render extent. The
   renderer generation selects the lighting geometry, shadow and material paths.
2. Admitted effects consume the matching frame's color, depth or published work
   before the game clears or reuses their source targets.
3. At presentation, the native path resolves the selected upscaler and composes
   world output with the separate display-sized SDR UI when available.
4. Submission completion gates GPU resource retirement. Presentation callbacks
   supply actual display timing independently of that completion.

See [Native Metal renderer](metal-renderer.md), [Memory and resource
lifetime](memory.md), and [Terrain shader ABI](terrain-shader-abi.md).
