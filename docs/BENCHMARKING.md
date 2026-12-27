# Metallum benchmark protocol

Start with the relevant entries in [OptimizationHistory](../OptimizationHistory.md).
Record one hypothesis, route, quality constraints and acceptance criteria.
Use the [launcher](../scripts/run_metal_benchmark.sh) and
[report tool](../tools/metal_benchmark_report.py) from the same revision.
The launcher drives a real fullscreen Minecraft client on Apple Silicon.
It holds a per-user host lock through preflight, build, execution and teardown.
Wait for an active run to finish. Close other game clients and avoid competing
GPU loads. Never run parallel GPU measurements.

All automated clients with `METALLUM_BENCHMARK=1` use zero master volume
from startup. The benchmark mixin leaves the saved sliders and system volume
untouched. Look for `METALLUM_BENCHMARK_AUDIO` before warmup. Compare runs
with the same audio policy because muted sources can skip sound processing.

From the project root, `scripts/agent.py preflight` runs the default static
26.2 route and settings through the official launcher with `--preflight-only`.
This is Tier A. To diagnose settings drift, use `scripts/agent.py fixture`
to test the tracked options and properties on private copies. This leaves
the existing preflight requirements in effect. The separate [26.4 image probe](AGENT_WORKFLOWS.md#iron-room)
is only for visual diagnosis.

## Fullscreen

The launcher requests game-controlled exclusive fullscreen. `BenchmarkDisplay`
checks the physical display and framebuffer before warmup and during the run.
GLFW monitor attachment on 26.2 and SDL exclusive mode on the ports distinguish
it from a macOS fullscreen Space. A window can appear briefly during setup,
a monitor transfer or teardown. Check `EVENT=WINDOW_READY` before
`EVENT=MEASURE_START`. Losing the target during measurement invalidates the run.
The old `METALLUM_BENCHMARK_CURRENT_WINDOW` override has been removed.
Manual play keeps its own window preferences. The interactive
`--spatial-fi-production-smoke` also uses the ordinary client window path.
It exits on manual close and collects no benchmark timings.

For a short display diagnostic, run `scripts/agent.py smoke --preflight-only`,
then `scripts/agent.py smoke`. This uses the 26.2 static route, spatial upscale
control, 600 warmup and 600 measured frames. Treat the result as Tier B.
For live stability diagnostics with `METALLUM_L2_NIGHT_STABILITY_PROFILE` set
to `light` or `heavy`, the launcher defaults `METALLUM_L2_TIMING_DETAIL` to 1
and rejects an explicit 0 before launching the client.

## Prepare the host

Use the configured 26.2 development checkout, ARM64 Java 25, Gradle wrapper,
Metal toolchain, Python 3 and APFS. The default display target is the built-in
Retina display at 3024×1964 and 120 Hz. A diagnostic override must match a
real GLFW video mode. A different display or resolution changes the workload.

- Choose a tracked [route](../benchmark/routes/) and [settings profile](../benchmark/settings/).
  Default `hdrtest-static-v1` freezes the simulation. Other routes exercise
  torch updates, movement, dynamic L6 coverage, foliage and lava.
- Supply a hash-verified read-only world under
  `run/benchmark-fixtures/<fixture-id>/world`. Keep `run/saves/`,
  `run/resourcepacks/`, `run/options.txt`, `run/data/fabric_default_resource_packs.json`
  and the expected HDR, renderer, MetalFX, Temporal and Sodium files in
  `run/config/`. These are private runtime inputs. A fresh clone needs provisioning.
- The runner checks settings, fixture and process isolation. Full runs use a
  disposable copy-on-write world. Respect its owner marker. Never alter the
  reference world or fabricate receipt data to make a run pass.
- Record version, source and artifact digests, display, output/render extents,
  HDR, scaler, lighting, GI, route, host thermal state and frame counts.
  [M1 Pro capability snapshot](../benchmark/current/M1_PRO_GPU_CAPABILITIES.json)
  describes a particular device. Recheck capabilities after a host change.

For a staged **26.4** development build with both port patches applied, use
[`--settings benchmark/settings/26.4/native-hdr-fancy-v1.json`](../benchmark/settings/26.4/native-hdr-fancy-v1.json).
The graphics settings match the 26.2 profile. The port loads the full Fabric
API 0.169.2 resource set and Sodium 0.9.4 writes `use_spherical_render_fog`
as `false`. Supply the matching Sodium file in the disposable profile before
launch. The settings ID names the shared output contract. Match both settings
digests within a series and keep the Minecraft versions separate.

### Match terrain across runs

For GPU comparisons, record the `METALLUM_TERRAIN_VOLUME` lines from the
Minecraft log alongside the timing windows. They cover CPU-authored Sodium
indexed-indirect snapshots during measurement. Divide world batches, draws
and indices by the reported frame count. Check the per-frame index minimum
and maximum as well. Shadow-map refreshes are counted separately and can
be intermittent. These numbers describe submitted work before rasterization.
They cannot establish visibility or image quality. Compare screenshots
and the lighting workload as well.

For dense local lighting, compare the L5 backlog and the L6 page sizes
within the measured windows. Check `voxel_clipmaps.dirty_bricks_remaining`
and `oldest_dirty_age` in the raw report with `READY`, `STALE`, `APPROXIMATE`,
`cachedEdges` and uploads in the Minecraft log. These log lines sample
individual frames. On the saved cave route the same 1328 sources and the
same terrain indices have produced very different shadow coverage.
Separate mismatched runs even when the launcher accepted their receipts.

### Compare SOLID and CUTOUT passes

Use a fresh client for each variant. Terrain pass sharing and tile lighting
are enabled by default. Leave the older compute experiment
`metallum.sparseSolidLive` off during these comparisons. Enabling it
takes precedence over both paths.

- `-Dmetallum.joinTerrainPasses=false` disables both paths for the control.
- `-Dmetallum.tileLocalLighting=false` keeps the regular shaders and allows
  the main Sodium CUTOUT layer to reuse the active SOLID encoder. Check
  `METALLUM_TERRAIN_JOINS` for the number of actual joins.
- With no overrides, eligible groups use tile lighting and share the
  encoder there. Other compatible groups can still use the regular join.
  Check `METALLUM_TILE_LIGHTING_VOLUME` during measurement.
  A group counts a terrain invocation, a resolve counts one lighting draw,
  and `joined` counts groups with SOLID and CUTOUT in a single encoder.
  The path requires native opaque terrain, adaptive local lighting and at
  least 12 nearby static sources. Ultra and authored LabPBR maps exclude it.
  It reuses the ordinary half-resolution field where eligible. Below 64
  sources it evaluates the deferred receivers at full resolution.

A startup message alone cannot establish coverage. Keep the light count,
dynamic shadow coverage and material packs matched between arms.
For both variants, `METALLUM_JOINED_SNAPSHOTS` reports the highest end
offset and largest capacity of an individual mapped buffer in bytes.
`secondary_batches` counts batches that needed another buffer in the same
submit. These slots are separate from the shared transient staging pool.
Detailed shader-stage timing forces a boundary between SOLID and CUTOUT.
Use regular timing to measure the shared pass.

### Compare the ocean and lava views

Two fixed cameras use the same settings profile `nether-lava-stress-v1`.

- `open-warm-ocean-v1` uses the existing `hdrtest-static-v1` fixture.
  The controller moves the player ticket to the ocean before freezing the
  integrated server. Inspect reflection capture, tracing and translucent
  composition separately. Detailed sun timing includes blits of cached
  static cascades, including frames without dynamic casters.
- `nether-lava-pregenerated-v1` needs its own hash-verified local fixture.
  It is a copy of the static fixture with four saved Nether region files.
  The controller waits for the complete client tracking footprint and
  terrain readiness. At 16 chunks expect `METALLUM_NETHER_READY` with
  `client_full=1057 tracked=1057`. Keep the original lava route for
  generation tests. Do not compare the two fixture IDs as a performance pair.

On the December 2026 26.2 fixture, the full lava shore submitted 1,933,332
world indices per frame. If a run shows 494,040, inspect the far bank and
the order of the two `setupFog` return injections. Sodium must snapshot
the final styled fog distance. The class load order alone no longer
determines callback order. These counts depend on the exact fixture,
Sodium version and settings.

## Commands and evidence levels

**A — preflight or smoke.** Verify local inputs and configuration. Preflight
alone does not clone the world, compile the renderer or measure performance.

```bash
scripts/run_metal_benchmark.sh --help
scripts/run_metal_benchmark.sh --preflight-only \
  --route benchmark/routes/hdrtest-static-v1.json \
  --settings benchmark/settings/native-hdr-fancy-v1.json
```

**B — diagnostic.** Use 600 warmup and 600 or 900 measured frames for a short
screen. Custom counts must be positive multiples of 300, at least 300.
Detailed timings split encoders. Use them for attribution only. Never compare
their total FPS with production FPS.

```bash
METALLUM_L2_WARMUP_FRAMES=600 METALLUM_L2_MEASURE_FRAMES=900 \
METALLUM_L2_TIMING_DETAIL=1 scripts/run_metal_benchmark.sh \
  --route benchmark/routes/hdrtest-l6-dynamic-v1.json --label l6-detail
```

For the dense glow-berry room use
`benchmark/routes/dense-cave-stage0-v2-stage3-ceiling-motion-v1.json`.
The room is built inside a disposable fixture. Keep held-light and coverage
checks enabled. For [live GI](GI.md) use `--gi-live --preflight-only` and the
matching dynamic profile. The default release workload requires GI off.
Image probes, validation layers, debug captures and FI cadence checks answer
separate questions. Use `--help` for their specific controls.

**C — production acceptance.** Default 1800 warmup and 3000 measured frames,
without detailed timing, validation layers, tracing or captures. Run at least
two independent baseline and two candidate runs, alternating order when
possible. Match settings, effective workload, display and thermal conditions.
Give each run a distinct label.

```bash
METALLUM_L2_TIMING_DETAIL=0 METALLUM_L2_METAL_VALIDATION=0 \
scripts/run_metal_benchmark.sh --no-capture-reference \
  --route benchmark/routes/hdrtest-static-v1.json \
  --settings benchmark/settings/native-hdr-fancy-v1.json \
  --lighting-preset balanced --label baseline-1
```

## Analyze the results

In `run/logs/metallum-benchmarks/`, match each `.raw.jsonl` to its
`.summary.json`, Minecraft and console logs and `.accepted.json` receipt.
The receipt binds local SHA-256 digests of inputs and output. It confirms
integrity only. Use actual file paths in place of A1, A2, B1 and B2 below.

```bash
python3 tools/metal_benchmark_report.py compare-multi --allow-source-change \
  --baseline A1.raw.jsonl A2.raw.jsonl --candidate B1.raw.jsonl B2.raw.jsonl
```

Use `compare` for a single pair. `--allow-source-change` permits intentional
source and artifact differences. Keep workload metadata fixed. `--provisional`
is diagnostic only. `compare-ablation` analyzes existing matched reports
with different ablation modes. Such deltas are non-additive. The launcher
has no generic ablation or screening switches.

- Reject missing or changing digests, failed teardown/restoration, surviving
  clients, command-buffer errors, invalid GPU samples, unexpected Vanilla
  fallback, private geometry heap fallback and L6 dynamic coverage failures.
  Check the log for `METALLUM_BENCHMARK EVENT=FAIL`.
- Record thermal changes. The release validator requires Nominal in every
  measured window. Even Fair makes the run diagnostic only.
  Cluster capacity drops indicate saturation. Report the counts and compare
  only like admission conditions.
- Read GPU p95, CPU submission, FPS and 1%/0.1% lows together. The analyzer
  aggregates 300-frame window summaries. A mean of p95 values is not a global
  percentile. Report spread, outliers, order sensitivity and visual changes.
- For on-display pacing use `extended_promotion_scheduler` within one display
  generation and `on_panel_interval_epoch`. Top-level `present_interval_ms`
  measures submission spacing. Diagnostic `METALLUM_BENCHMARK_PANEL_INTERVALS=1`
  exports up to 1024 recent intervals (0 real, 1 generated, 2 paired real).
  Compute lows only over intervals fully covered by that ring.

## Record a decision

Use **PROVEN** for matched reproducible Tier C evidence or a directly queried
capability, **SUPPORTED** for limited experiments, **SPECULATIVE** for an
untested mechanism and **UNKNOWN** when evidence is missing. A regression in
correctness stops a candidate even before performance acceptance. A short
screen can justify shelving it but cannot establish production speed.

Record the tested revision, affected code, route, evidence level, observed
effect, decision and reason to revisit. Recheck the source after a rollback.
Remove rejected code and avoid repeating it without new evidence. Lowering
quality or changing distance, light admission or sample counts requires a
separate product decision. Never claim such a change as a free speedup.
