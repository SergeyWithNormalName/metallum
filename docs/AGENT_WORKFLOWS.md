# MacLuma agent workflows

Run [the helper](../scripts/agent.py) from the project root. It resolves relative
paths there and selects JDK 25 on macOS. No helper command installs a mod.
Read [project rules](../AGENTS.md) and [build targets](../README.md#build) first.

```bash
scripts/agent.py doctor
scripts/agent.py ports
scripts/agent.py test lighting reflections --target 26.4 --plan
```

- `doctor` prints local Git state, free space and tool versions. Missing fixture or
  settings can block a full check. Focused tests may still work.
- `ports` stages the current files and applies both overlays in order. This tests
  patch context only. Inspect the resulting behavior on the intended version.
- Remove `--plan` to run offline. Default target is 26.2. Tests on 26.3 and 26.4
  build a fresh port JAR in `build/libs/`. Save baseline bytes before rebuilding.
  With a cold cache follow the build guide, using `--no-install` before Gradle flags.
- `native <part-of-symbol>` locates an export and its literal Java binding.
  See the [native code map](NATIVE_MAP.md) for subsystem boundaries.
- `smoke --preflight-only` checks the 26.2 static diagnostic profile.
  `smoke` runs it in exclusive fullscreen. Follow the
  [display checks](BENCHMARKING.md#fullscreen) before interpreting the log.
- `test`, `room`, `fixture`, `smoke` and `preflight` use the benchmark host lock. Coordinate with
  manual clients and direct Gradle runs too. Wait on exit 75. Never bypass the lock.
- `preflight` checks the default 26.2 benchmark against the **current** inputs.
  If options have drifted, run `scripts/agent.py fixture`. It validates the route
  and world hash, applies the tracked profile to temporary copies and checks the
  result with local Sodium and pack inputs. It cannot certify current settings,
  display, launch or performance. Keep the preflight failure in the report.
  For FPS follow the
  [measurement protocol](BENCHMARKING.md). Keep private data under ignored paths.

| Change | Suites for iteration |
| --- | --- |
| Terrain, light, shadows | `lighting` |
| Reflection hit, water, material | `reflections shaders` |
| Preset, style, options | `settings` |
| DRS, MetalFX, run windows | `temporal` |
| Native ABI, binding, device | `backend native` |
| Final base or port verification | `full` on each required target |

For changes to the helper run `python3 tools/test_agent_workflows.py`. After
staging documentation run `python3 tools/check_doc_links.py`.

## Temporary storage

Estimate peak growth including cloned data that Minecraft will rewrite, shader
caches and captured frames. The check leaves a 25 GiB reserve on the checkout's
volume. It reports the result without creating a workspace.

```bash
scripts/agent_scratch.py check --reserve-gib 8
scripts/agent_scratch.py run --reserve-gib 8 -- bash ./path/to/local-probe.sh
```

Put disposable game copies, copied worlds, raw captures and intermediate builds
under the exported `AGENT_SCRATCH` directory. Write evidence named in the task
to a separate ignored path such as `run/visual-qa/` before the command returns.
Run clients in the foreground and wait for all helper processes. The wrapper
sets `TMPDIR` and `CLANG_MODULE_CACHE_PATH` for the child. On macOS, if the checkout
path contains non-ASCII characters, `TMPDIR` points to the same workspace through
a temporary ASCII symlink to avoid a Swift driver crash. For a direct Swift
build use `swiftc -module-cache-path "$CLANG_MODULE_CACHE_PATH" …`, and for
Clang pass `-fmodules-cache-path="$CLANG_MODULE_CACHE_PATH"` where applicable.

A successful job removes its own workspace. Failed jobs or jobs with a
remaining process group retain the printed path. Review what remains there
before another large batch. Restarting the helper only creates a new isolated
workspace. Keep source fixtures, user saves, installed profiles, and recovery
archives outside managed scratch.

## Find the failing step

| Symptom | Trace in order | First check |
| --- | --- | --- |
| Wrong window or result size | Launcher arguments → `MetalFxBenchmarkController.arm` → `driveWindow` → `BenchmarkDisplay` | Check `WINDOW_READY`, then monitor attachment and backing pixels |
| Dropped benchmark frames or missing results | `onPresentedFrame` → `runtimePacingMismatch` → `pollBenchmarkReports` | Match the first failed event to the segment and phase |
| Unexpected FI rate | `FrameInterpolationMeasurement.begin` and `finish` → `FrameInterpolationAcceptance` | Compare the start and end snapshots before changing thresholds |
| GI sample or image missing | `driveVisualProbeReadiness` → GPU direct and field probes → `driveVisualImageProbeLifecycle` | Match the binding, world and frame in the same receipt |
| Wrong shader or depth after a resize | `MetalDevice.invalidateFrameForResizeBoundary` → `publishFrameState` → affected binding | Check frame and renderer generation, extent and active specialization |

For version-specific behavior, search the method name in both port patches.
An archived tool may still refer to the previous layout. For the G4 historical
snapshot use `giG4TransportContractTest` through the current Gradle build.

## Review

1. Use `git status -sb`, `git worktree list`, `git show <revision>` and
   `git merge-base --is-ancestor <revision> main` (0 means present). Inspect
   subsequent changes and local edits. Keep unrelated work intact.
2. Write down the symptom and one condition that should reverse it. Check both
   sides on the same version. Record Git revision, local diff, JAR SHA-256,
   active renderer, actual settings and scenario. Stored presets may resolve
   to Custom at runtime. Inspect any changed hashes against the generated source.
3. Report evidence, regressions, untested paths and installation separately.
   Commit tested changes by scope. For an authorized install follow the build
   guide and compare the installed bytes with the tested JAR. Preserve the backup.

### Which JAR did the player run?

Run `scripts/agent.py profile --jar build/libs/macluma-mc26.4-1.0.0.jar` with
the exact tested file. This reads the 26.4 Metal mods directory and fails on
missing, duplicate or different MacLuma artifacts. A renamed JAR counts.
Compare against the tested bytes again after installation. Check the start and
end times in the profile's latest.log. A match on disk does not identify an
already-running session or prove that the build came from the current commit.

## Iron room

This launches a real fullscreen **26.4** client and automatically stops it.
Save and close Minecraft first. Use a closed, trusted private 26.4 Overworld
snapshot under `run/` with one player file under `players/data/`, no symlinks
and no interactive prompts. Use a separate snapshot from the benchmark fixture.
The runner needs local ElyPrismLauncher 26.4 Metal metadata, libraries, assets,
Fabric API, Sodium, Distant Horizons, the cached Loom client and APFS clone support.
Comparison requires Python with Pillow.

```bash
scripts/agent.py room --world run/private/world --jar run/private/before.jar
scripts/agent.py room --world run/private/world --jar build/libs/macluma-mc26.4-1.0.0.jar
# Use the two printed case directories
scripts/agent.py compare run/visual-qa/room-FIRST run/visual-qa/room-SECOND
```

The [runner](../tools/visual_qa/room.py) stages a private game, copied settings,
six chunks, vanilla packs, muted audio and disabled MacLuma overlay. A separate
[diagnostic mixin](../tools/visual_qa/RoomMixin.java) modifies only the clone.
It sets clear noon, teleports to (340.5, 121, -376.5) and builds an iron room.
After settling it records closed, open, restored, closed unlit and open unlit
views with the same camera. The opening is one ceiling block.

Inspect `console.log`, `capture.json` and `game/screenshots/` in each case.
After a successful capture the copied QA world is removed. Pass
`--keep-world-copy` to keep it for a follow-up. Failed captures retain the
copied world and diagnostic files.
Check `ROOM_FULLSCREEN` for the SDL display and framebuffer before comparing.
Check the actual room, pose, bright opening, torch and absence of menus. Reject
invalid controls. Compare checks input and image hashes, logged settings and
dimensions. Inspect the median right-wall display RGB with the torch on and off
for each roof state. Check that closing the roof restores the original appearance.
Auto scaling, reflections and exposure can vary. This probe cannot certify
linear radiance, motion quality, authored materials or FPS. Keep runs private.

### Saved room

To reproduce a player report, point the same runner at a private snapshot
of the original room. Keep the camera aimed at an iron wall with one torch
visible. Use the closed state as the starting point. Pass the opening and
torch coordinates and a fixed clock value. The following coordinates are
examples and must match blocks in that snapshot.

```bash
scripts/agent.py room --world run/private/world --jar run/private/before.jar \
  --wall 10 66 -3 --torch 12 66 -5 --ticks 20500
# Repeat with the other JAR and the same arguments, then use the printed directories.
scripts/agent.py compare run/visual-qa/room-FIRST run/visual-qa/room-SECOND \
  --roi 0.81 0.34 0.93 0.54 --min-red 30
```

This preserves the saved pose and room instead of building the noon fixture.
The copy must contain the iron block and a regular floor or wall torch.
The runner checks their block states and records two extra views 18 rendered
frames after the opening and closing commands. Inspect the actual transitions.
These are samples, not an exhaustive frame history. Both directories must
have matching inputs, saved coordinates, clock, renderer and diagnostic mod.

Use `--roi left top right bottom` in normalized image coordinates to select a
patch of the same wall, clear of the flame, opening and HUD. For each roof or
wall state, subtract the unlit wall median from the lit median. Optional
`--min-red` checks the **second** run against a scene-specific minimum display
red delta for all lit samples, including opening and closing. Select it from
known good and bad controls for that scene. Omit it for exploratory comparisons.
The example value is specific to a warm torch at night. Do not use it as a
universal light threshold.

## Refactoring

Start with one pure boundary and keep the existing call order. Compare generated
shader hashes and run the original test assertions before and after extraction.

For **trusted local builds** run `scripts/agent.py shader-diff BEFORE.jar AFTER.jar`
on the same Minecraft target. This executes Java class initialization in two
separate class loaders and compares four UTF-8 fragments (full, ambient and
both Sodium direct blocks). A mismatch prints the first differing byte and
line. Native Metal, later rewrites and in-game behavior need their own tests.

[LightingFragmentSource](../src/main/java/com/metallum/client/lighting/shader/LightingFragmentSource.java)
defines the ABI and assembly order. In its package, follow this map.

| Concern | GLSL source class |
| --- | --- |
| World coordinates, finish, waves, GGX | `SurfaceMaterialGlsl` |
| Sun, moon and clouds reflected in water | `CelestialReflectionGlsl` |
| Sky lighting, sun shadows, caustics | `EnvironmentLightingGlsl` |
| Screen-space tracing and environment response | `SurfaceReflectionGlsl` |
| Voxel bounds, proxies and ray traversal | `VoxelTraversalGlsl` |
| Filtered shadow atlas and fallback | `VoxelShadowCacheGlsl` |
| Local diffuse and area highlights | `ClusterLightingGlsl`, `EmitterHighlightGlsl` |

- `AdvancedDirectLightingShaderPatcher` selects variants. `AmbientLightingShader`
  specializes the shared source. `ShaderSourceEdits` checks exact replacements.
  `SodiumReflectionShader` owns reflection helpers. Check both port patches.
- `MetalFxBenchmarkController` owns client state. `BenchmarkEnvironment` parses
  runner inputs. `BenchmarkDisplay` owns monitor selection and transitions.
  `FrameInterpolationMeasurement` samples `FrameInterpolationCounters`.
  `FrameInterpolationAcceptance` checks transport and cadence.
  Keep the measurement window, thresholds and report fields stable.
- For `MetallumNative.swift`, `MetalDevice` and interpolation lifecycle code,
  map handle ownership and completion paths first. Add tests for failure,
  replacement and in-flight teardown before moving state across boundaries.
