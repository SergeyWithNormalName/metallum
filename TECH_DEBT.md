# Engineering backlog

Use [the documentation map](docs/README.md) for current behavior and
[baseline decisions](docs/BASELINE.md) before starting from an old patch.
These are investigation and verification targets. Priority depends on the
reproduction case and user impact.

## Correctness and stability

| Area | What remains to verify | Useful check |
| --- | --- | --- |
| Resource bindings | Packet encoding holds resolved resources until all commands have been encoded. Raw addresses can still be reused after retirement. | Run `resourceBindingAbiNativeValidation` and stress device replacement. Keep the buffer and texture/sampler registries in sync with every export and release. |
| Hybrid reflections | Screen-space hits depend on available scene data. Water-only startup, thin foliage, glass and ice share buffers. | Run `hybridWaterSsrValidation`, then replay motion across a shoreline and sloped ice with Geometry available and unavailable. Check occlusion, seams and temporal trails at the same camera poses. |
| GI continuity | A ready field can still be stale during movement or after a light is removed. | Check [GI publication](docs/GI.md), scroll boundaries and torch placement/removal in a fixed world. Compare both the terrain binding and the image. |
| Settings and ports | Base tests cannot exercise each version's real Sodium menu. | Open fresh and migrated profiles, verify saved Off, presets, custom scaling and failed style saves, then restart. Check [port pins](README.md#build). |
| Shader failures | Optional shader preflights have fallback paths. Required initialization failures still need actionable diagnostics. | Preserve the first compiler error and effective lighting mode. Test missing library, failed pipeline and cold/warm cache paths separately. |

## Renderer boundaries

- `MetalDevice` still owns several phases of a frame and
  `MetalFxBenchmarkController` coordinates many route-specific probes. Use
  the [entry points](docs/AGENT_WORKFLOWS.md#find-the-failing-step) to
  isolate a phase. Exercise its error and teardown paths before moving state.
- Swift extensions in different files share module access. Keep interpolation
  state behind [its coordinator](docs/NATIVE_MAP.md#frame-interpolation).
  Run `scripts/agent.py native` for obvious ownership violations. Review
  synchronization and in-flight references separately.

## Temporal and presentation

- Follow the live draw path before claiming per-object motion. Transform
  history and replay tests alone cannot prove that entity vertex/index
  buffers are captured and retained for the GPU. Test moving and teleporting
  entities with camera motion and history reset.
- [Apple FI](OptimizationHistory.md#apple-fi-20261213) is diagnostic only.
  [Presentation timing](docs/promotion-frame-scheduler.md) describes the
  remaining code. Count delivered intermediate frames and compare with
  ordinary gameplay at the user's original FPS limit. The former custom
  algorithms and their measurements are inapplicable. A generated drawable
  may also duplicate the real image after seeded UI composition. Inspect
  frame content before crediting any apparent uplift.

## Performance hypotheses

- **Frame pacing after the December 12 audit.** In the matched 26.2 Nether
  runs, mean CPU submission fell from 4.94 to 4.66 ms, while 1% low fell
  from 37.86 to 36.38 FPS. The [decision log](OptimizationHistory.md)
  records the mixed result. Separate submit spacing from actual on-panel
  intervals, then isolate wait locations with identical geometry.

- The [Nether investigation](OptimizationHistory.md#nether-audit-cfc00487)
  found waits during ring rotation. Moving only the Sodium fence transferred
  the wait to Minecraft dynamic uniforms. Measure the whole queue and
  presentation latency before changing submission lifetime again.
- Check pressure on the L6 atlas while moving. Trace the age and cause of
  blocked uploads per stable ID. The historical count of one pending page
  alone cannot establish starvation. One 26.4 control on
  `dense-cave-stage0-v2-stage3-ceiling-motion-v1` had 12 unresolved L5 bricks
  in all ten measured windows, 6–7 stale L6 pages at the sampled frames and
  about 1.4 MiB of shared-to-private copies per frame. Other runs drained the
  queue. A separate saved-cave reproduction traced 29 blocked bricks
  to same-frame duplicate reflection preloads, now deferred. Seven IDs
  repeatedly uploaded in a 20-submit sample were disjoint from the traced
  page builds blocked on missing geometry. Verify the replacement policy
  independently before attributing that traffic or the moving case to the
  same cause.
- Verify recovery in newly exposed outer GI cascades, where existing
  meshes may never have had a capture. Count retained CPU arrays outside
  all clipmaps and compare scroll recovery against a stationary rebuild.
  L5 packs one material per block. Waterlogged structural geometry uses
  the solid shape, without a second optical layer in its cavities.
- Profile opaque terrain at fixed coverage and light order. Isolate the
  receiver pass and Hi-Z build on small reflectors before pruning work.
  Preserve long rays and glass depth. Check actual HDR workspace allocations
  through dynamic resolution changes before retaining more GPU memory.

Capture blocked time and owner stacks before changing synchronization.
Separate worker publication, pipeline compilation, MetalFX initialization
and GPU backlog. Confirm an improvement using
[the benchmark protocol](docs/BENCHMARKING.md).
