# MacLuma native code map

Start with the exported name or part of it. From the repository root run

```bash
scripts/agent.py native telemetry_counter
scripts/agent.py test native backend --target 26.4 --plan
```

The first command prints the Swift implementation and any literal Java binding
in the **26.2** tree. Follow the method handle to the call site. Check
[port changes](../gradle/) in order, first 26.3, then 26.4. Remove `--plan`
to test the staged target. For a new export, check Java argument order and
widths against the Swift declaration, then check the Metal packet layout.
The source check catches duplicate exports, missing literal bindings, gaps in
interpolation counter indices and references outside the coordinator subsystem.
It cannot verify dynamic lookups, signature types or counter semantics.

## Where to edit

[MetalNativeBridge](../src/main/java/com/metallum/client/metal/render/bridge/MetalNativeBridge.java)
owns Panama bindings. `NativeLibraryResources` handles packaged native files.
[MetalDevice](../src/main/java/com/metallum/client/metal/render/MetalDevice.java)
owns frame sequencing. In its package, `ShaderFlavorSource` selects shader
specializations and `GodRayWorldDepthSlot` tracks the world depth input.

All files under [native](../src/main/native/) build into the same Swift module.
Keep single-file helpers private. An internal member shared across files still
belongs to its original owner. Retain lock scopes, thread affinity, encoder
order and completion handlers when moving code.

| Subject | First place to look under src/main/native |
| --- | --- |
| Shared state, device setup and teardown | [MetallumNative.swift](../src/main/native/MetallumNative.swift) |
| Window and display integration | [display](../src/main/native/display/) |
| Handles, retention and static heap | [memory](../src/main/native/memory/) |
| Command buffers and render encoders | [commands](../src/main/native/commands/) |
| Compilation, built-ins and presentation pipelines | [pipeline](../src/main/native/pipeline/) |
| Frame packets, graph, entity motion and temporal diagnostics | [frame](../src/main/native/frame/) |
| Clustered lights, shadows and voxel clipmap | [lighting](../src/main/native/lighting/) |
| GI source, transport, live field, receiver and telemetry | [gi](../src/main/native/gi/) and [GI contracts](GI.md) |
| Frozen reflections and Hi-Z | [reflections](../src/main/native/reflections/) |
| Composition, color, previews and presentation | [hdr](../src/main/native/hdr/) |
| MetalFX resources, spatial and temporal scaling | [scaling](../src/main/native/scaling/) |
| Counters, tracked encoders and timing reports | [timing](../src/main/native/timing/) |
| Experimental Metal Delta entry points | [lab](../src/main/native/lab/) |

## Frame interpolation

[The coordinator](../src/main/native/MetallumFrameInterpolationCoordinator.swift)
owns stored state and initialization. Its [extensions](../src/main/native/interpolation/)
share that instance. Follow one submitted frame through these responsibilities.

1. Start at `FiBridge`, `FiRegistry` and `FiTypes` for handles and entry points.
2. Check eligibility in `FiAdmission`, `FiRouting` and `FiCadence`.
3. Trace the same slot through `FiSlotOwnership`, `FiEncoding`,
   `FiPresentation` and `FiCompletion`. Include failure exits.
4. Check resets and shutdown in `FiHealth` and `FiLifecycle`. Exercise
   `FiStress*` and `FiValidation` via the native test suite.
5. Check `FiImageProbe` and `FiTelemetry` against the
   [Java benchmark](../src/main/java/com/metallum/client/benchmark/).
   Keep counter indices in sync with `FrameInterpolationCounters`. Check
   sampling boundaries in `FrameInterpolationMeasurement` and thresholds in
   `FrameInterpolationAcceptance`.

For a move, preserve a same-target baseline. Compare C exports and packet
tests, run `scripts/agent.py ports`, then follow the
[client checks](AGENT_WORKFLOWS.md). For a lifetime change also test the
failure, replacement and teardown cases in [resource lifetime](memory.md).
