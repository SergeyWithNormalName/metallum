<img src="src/main/resources/assets/metallum/icon.png" width="112" height="112" align="right" alt="MacLuma">

# MacLuma

**Native Metal rendering for Minecraft Java Edition on Apple Silicon.**

[Download MacLuma](https://github.com/SergeyWithNormalName/metallum/releases/latest) ·
[Installation](#compatibility-and-getting-started) · [Screenshots](docs/RELEASE.md#in-game) · [Release notes](docs/RELEASE.md)

MacLuma is a fork of [Metallum by Kokodio](https://github.com/kokodio/metallum), which brought native Metal rendering to Minecraft Java Edition. I reworked the renderer to bring richer lighting and reflections to Apple Silicon Macs while keeping frame rates playable.

[![Lanterns on a bridge in the cherry grove](docs/images/cherry-grove.jpg)](docs/RELEASE.md#in-game)

Unofficial community mod for Minecraft. Independently developed and unaffiliated
with Mojang or Microsoft.

## What you’ll see

Light passes through stained glass and spills onto the floor. Rain leaves puddles
that reflect nearby lanterns. Underwater, shafts of sunlight reach the seabed.
Hybrid reflections can show objects outside your field of view.

Choose from four quality presets, then adjust the look independently in the
style editor. MacLuma supports LabPBR resource packs, HDR on compatible displays
and dynamic MetalFX upscaling.

[See my M1 Pro frame rates and settings](docs/RELEASE.md#performance-on-my-mac) ·
[Report an issue](https://github.com/SergeyWithNormalName/metallum/issues) ·
[Contribute](https://github.com/SergeyWithNormalName/metallum/pulls)

## Rendering features

| Area | Implemented capabilities |
| --- | --- |
| Native rendering | Metal backend, Java–Swift integration through Project Panama, deferred GPU resource retirement |
| HDR / EDR | FP16 scene output, display-headroom-aware highlights, emissive bloom and a separate SDR HUD/UI |
| Direct lighting | Clustered block, held and supported moving lights; sun/moon lighting and cascaded shadows |
| Local shadows | Voxel occupancy clipmaps and bounded local-light shadow pages |
| Materials and water | Material-aware surface response, water waves, transmission/absorption and underwater caustics |
| Atmosphere | Cloud shadows, volumetric light scattering and optional heat haze above fire, lit campfires and exposed lava |
| Reflections | Hybrid screen-space and world reflections for water and eligible surfaces |
| Global illumination | Optional voxel-based, bounded one-bounce diffuse lighting with live updates |
| MetalFX | Spatial scaling, fixed Temporal presets and Dynamic Temporal resolution selection |
| Presentation | ProMotion-aware frame scheduling |

### Known limits

- **Reflections** may lose detail near screen edges. The world-space component
  remains experimental.
- **Global illumination (GI)** is experimental. Indirect light can take a moment
  to update when you place or remove a light source, fly quickly or teleport.
  High and Ultra enable it.
  To keep your other quality settings, disable GI separately and restart.
- **Temporal scaling** currently uses camera/static-depth motion. Live per-object
  entity velocity is not connected to the draw path yet.
- **Apple MetalFX Frame Interpolation** is retired from gameplay and
  remains available only in internal diagnostics. [Gameplay measurements](OptimizationHistory.md#apple-fi-20261213)
  explain why it is absent from the settings menu.

## Compatibility and getting started

Choose the MacLuma JAR for your Minecraft version.

| Minecraft Java Edition | Fabric Loader | Terrain integration |
| --- | --- | --- |
| 26.4 (primary) | 0.20.1 or newer | Sodium 0.9.4+mc26.4 and Fabric API 0.169.2+26.4 (required) |
| 26.2 | 0.19.3 used for builds, 0.20.1 tested with Dynamic GI, minimum 0.19.2 | Sodium 0.9.1+mc26.2 (required) |
| 26.3 | 0.20.1 or newer | Sodium 0.9.2+mc26.3 (required) |

These versions require ARM64 Java 25 or newer and an Apple Silicon Mac.
The native library targets macOS 14.0 or later.

MetalFX features have additional OS/device capability checks. An EDR-capable display is needed for HDR
highlights; SDR output is available on other displays.

[Distant Horizons](docs/DISTANT_HORIZONS.md) is optional on 26.4. The Metal integration supports DH 3.4.1 and 3.5.0.
Install its matching JAR separately. Start with 8 full-detail chunks and
96 chunks of distant terrain, with the DH rendering engine set to AUTO.

Iris is not supported. Compatibility with arbitrary rendering mods and resource
packs is not guaranteed.

On 26.3 and 26.4, the Metal backend uses Minecraft's classic transparency path for water
and translucent blocks. The experimental Sodium terrain relight diagnostics
are available on 26.2.

1. Install the matching Fabric Loader, Java and terrain integration from the table.
2. Put the MacLuma JAR for your game version into the Fabric instance's `mods`
   folder. Remove any older MacLuma or Metallum JAR. Both use the same mod ID.
3. Leave the graphics API on **Prefer Metal**. This is the default with MacLuma
   installed. If you previously selected OpenGL or Vulkan, switch back to
   **Prefer Metal** and restart Minecraft.
4. Quick settings select **Graphics Quality** and **Style**. Fresh profiles use
   Medium and Natural. Low starts MetalFX Spatial at 50%. Medium, High and
   Ultra use Dynamic Temporal. Both adjust the world resolution to target FPS.
   Advanced controls retain the output resolution, target and optional FPS cap
   across preset changes. Changing the scaler or minimum manually shows Custom.
   **Options → MacLuma** opens the detailed settings. Restart after changing
   quality presets. Adjust **Heat Haze** under **Visual Style → General**
   without restarting. Its strength is saved with the style and stays the
   same when you switch quality presets.
   On first launch, Dynamic Temporal prepares MetalFX on the loading screen.
   Shader compilation and MetalFX setup can each take tens of seconds.
   Changing resource packs can also pause the game while Metal compiles
   shaders for new materials.
5. HDR defaults to `auto`, with EDR scene output on a compatible display and SDR otherwise.
   See [HDR configuration](docs/HDR.md) for modes, bloom and diagnostics.

## Performance and current work

There is no general FPS uplift claim or promised target framerate. Cost depends
on the world, resolution, lighting workload, selected effects and hardware.
For repeatable comparisons, see [profiling](docs/performance.md),
[benchmark methodology](docs/BENCHMARKING.md) and the
[optimization history](OptimizationHistory.md). The
[engineering backlog](TECH_DEBT.md) lists remaining visual and runtime checks.

## Build

Building the native backend requires an Apple Silicon Mac, Java 25+, and
Xcode 26 or newer with the Metal toolchain installed.
Dynamic Temporal with Frame Interpolation uses the macOS 27 APIs and requires
an Xcode 27 build.

```bash
./compile.command
```

The default build produces `macluma-mc26.4-<mod version>.jar` in
`build/libs/` and installs it in the existing ElyPrismLauncher profile
`26.4 Metal/minecraft/mods/`. The 26.2 and 26.4 installers identify existing copies
by Fabric mod ID, including renamed JARs. They archive previous builds in the
profile's `.metallum-backups/` and verify that exactly one active MacLuma JAR remains
and matches the build.
All JARs are written to `build/libs/`. Add `--offline` after the target
when the Gradle and game dependencies are cached.

| Command | Target | Additional output |
| --- | --- | --- |
| `./compile.command` | 26.4 | 26.4 Metal profile |
| `./compile.command --no-install` | 26.4 by default | Build only, also works with an explicit target |
| `./compile.command --check-ports` | 26.3 then 26.4 | Temporary patch application only |
| `./compile.command --minecraft 26.3` | 26.3 | Build only |
| `./compile.command --minecraft 26.2` | 26.2 | Root `HDRMetal.jar` and existing `26.2 Metal` profile |

The build applies [the 26.3 compatibility patch](gradle/minecraft-26.3.patch)
to a temporary copy of the current sources. The 26.4 build applies
[its RenderPearl and Sodium integration](gradle/minecraft-26.4.patch) on top of that patch.
Edit the base sources and portable patches. The staging directory is removed
on exit.

### Verification

For [focused checks and visual comparisons](docs/AGENT_WORKFLOWS.md) use
`scripts/agent.py`. For a full release check without installation use
`./compile.command --no-install check`. Put wrapper flags before Gradle arguments.

Run `./gradlew check` for the base sources. The full suite requires Python 3
with NumPy and Pillow. On macOS the suite includes
offscreen GPU validation and local benchmark fixture checks. The latter
require [configured runtime inputs](docs/BENCHMARKING.md). For a focused
settings and water check, run

```bash
./gradlew sodiumConfigUnitTest rendererArchitectureUnitTest hybridWaterSsrValidation
```

For the 26.4 port, `./compile.command check` stages a private fixture
copy and installs the JAR on success. Packaging without `check` skips the
suite.

The 26.2 development client can be run separately:

```bash
./gradlew runClient
```

For Metal API/shader validation:

```bash
MTL_DEBUG_LAYER=1 MTL_SHADER_VALIDATION=1 ./gradlew runClient
```

Validation runs help find rendering errors; they are not performance benchmarks.

Version tags trigger a build. To let CI publish releases, set the repository
variable `AUTO_PUBLISH_RELEASES` to `true`. Leave it unset when uploading
tested JARs manually. The automated publisher checks the tag against
`mod_version` and attaches three JARs and their checksum manifest. When
`MODRINTH_PROJECT_ID` and `MODRINTH_TOKEN` are configured, it publishes each
Minecraft target separately. Versions with `-alpha` use the alpha channel.
Other prereleases, including RC builds, use beta. Stable versions use release.

## Documentation and credits

[Documentation map](docs/README.md) · [Architecture](docs/architecture.md) ·
[Resource lifetime](docs/memory.md) · [Temporal / DRS](docs/TEMPORAL_UPSCALING_DRS.md) ·
[Frame scheduler](docs/promotion-frame-scheduler.md) · [Agent guide](AGENTS.md)

This is a development fork of [kokodio/metallum](https://github.com/kokodio/metallum).
Upstream authorship and the MIT license are retained. Adapted work from other
forks and its integration decisions are recorded in [THANKS.md](THANKS.md).
See [LICENSE](LICENSE) for the license terms.

## Special thanks

Thank you to **nebulark** for testing MacLuma and to **kokodio** for creating
the original [Metallum](https://github.com/kokodio/metallum) that made this project possible.
