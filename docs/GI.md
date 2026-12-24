# Global illumination

## Current runtime

[RendererConfig](../src/main/java/com/metallum/client/renderer/RendererConfig.java)
reads `metallum-renderer.properties`. On startup
[GiLiveRuntime](../src/main/java/com/metallum/client/gi/live/GiLiveRuntime.java)
requires both improved lighting and `globalIllumination=dynamic`. Restart the
client after changing admission. A fresh profile uses Natural and Medium.
[GraphicsPreset](../src/main/java/com/metallum/client/renderer/GraphicsPreset.java)
sets GI off on Low and Medium and dynamic on High and Ultra. Check saved settings
when comparing profiles.

Follow the [GI packages](../src/main/java/com/metallum/client/gi/) in this order.

1. Accepted terrain geometry supplies material and emission data. The semantic
   field distinguishes emitted light from reflected light.
2. Direct sources populate irradiance. Transport applies surface response
   for one diffuse bounce. Keep the direct and transported fields separate.
3. The live coordinator schedules updates and rejects stale world, device
   and source generations. Verify publication and the terrain binding for
   the same frame. A queued update alone cannot establish a visible result.
4. For disappearing light, compare stationary and scrolling views, then
   place and remove an emitter. Check ready masks, pending and discarded
   work, zero bindings, field generation and source tick. Recheck a dimension
   transition before concluding that a field is permanently stale.

## Recovery under load

G3 normally orders direct-light work by age and cascade. While a live C0
geometry replay blocks publication, the first quarter of each batch keeps
that ordering. The rest prefers C0 and uses any remaining capacity for
older work. The batch limit stays at 16. Check C1 and C2 progress as well
as C0 when testing continuous motion.

G6 invalidates a cascade for each new geometry serial. Once it accepts a
plan, the required and exact masks track work still owed for that serial.
Keep the debt until the whole cascade converges. Reapplying the full
invalidation on every unrelated source change can starve recovery.
Test this with a new blocker and changing source epochs between batches.

Distinguish the first usable near brick from all 64 near bricks being
exact. A large teleport can also register as a scroll if only an outer
cascade overlaps. Record the distance and check the actual terrain binding.

## Verification

```bash
./gradlew giDirectSourceCpuUnitTest giLiveCpuUnitTest giLiveWarmRetainedScrollGpuValidation
./gradlew giG0FixtureContractTest giG1FieldContractTest giG2SemanticContractTest giG3SourceContractTest
./gradlew giG4TransportContractTest giG6TopologySuccessorContractTest giQualityAcceptanceContractTest
scripts/run_metal_benchmark.sh --gi-live --preflight-only
```

The preflight needs local fixtures and matching settings. See
[benchmarking](BENCHMARKING.md) before launching a real client. Use
[the visual probe](GI_VISUAL_PROBE.md) for controlled image evidence. Keep
private G2–G5 diagnostic flags separate from ordinary G6 runs.

## Frozen test inputs

[Transport G4](GI_G4.md), [receiver G5](GI_G5.md) and [live G6](GI_G6.md)
document specific historical acceptance stages. Their stop gates and dates
refer to those stages. The [G4 validator](../tools/gi_g4_contract.py) pins
the G4 document hash and checks successor markers. The
[G5 validator](../tools/gi_g5_contract.py) checks the receiver procedure.
Preserve these inputs and [evidence bundles](../benchmark/gi/evidence/).
Look up earlier isolated stage reports with `git show 7e1da462:docs/GI_G3.md`
or the corresponding G0–G2 filename.
