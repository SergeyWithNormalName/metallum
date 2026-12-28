## MacLuma 1.0.0 for Apple Silicon

MacLuma is a fork of [Metallum by Kokodio](https://github.com/kokodio/metallum), which brought native Metal rendering to Minecraft Java Edition. I reworked the renderer to bring richer lighting and reflections to Apple Silicon Macs while keeping frame rates playable.

<!-- gallery:start -->

[![Floating candles beneath a bridge in a cherry grove](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-cherry.png)](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-cherry.png)

<!-- gallery:end -->

### What’s included

- RGB lighting from blocks, items in your hand and moving light sources
- Dynamic sun and moon shadows, plus voxel shadows from local lights
- Volumetric rays from the sun and local light sources
- Hybrid reflections on water, ice, wet surfaces and metals, including objects outside the camera’s view
- Indirect lighting and colored light passing through stained glass
- Underwater light shafts and rippling patterns of sunlight on the seabed
- Rain puddles, swaying plants and heat shimmer above fire and lava
- HDR output on compatible displays and support for LabPBR resource packs
- Dynamic MetalFX upscaling to help maintain your target frame rate
- Four quality presets and a separate style editor with built-in looks and custom presets
- Sodium integration on all three versions, with optional Distant Horizons support on 26.4

And plenty of little details to discover :)

### Performance on my Mac

These are the frame rates I saw while playing Minecraft 26.4 on an **M1 Pro with 16 GB of unified memory**. I allocated 7 GiB to Java and used a **3024 × 1898** output resolution.

**Sodium 0.9.4** · Render distance 6 chunks · Simulation distance 12 chunks

**Distant Horizons** · LOD distance 32 chunks · Medium quality · Low CPU load

| Quality | FPS | MetalFX mode | Render scale |
| --- | ---: | --- | ---: |
| Low | ~60 | Spatial | 70% |
| Low | 90–100 | Spatial | 50% |
| Medium | 50–70 | Temporal | 40% |
| High | 40–60 | Temporal | 40% |
| Ultra | 30–40 | Temporal | 40% |

The percentages refer to the internal render scale. FPS varies with the scene, hardware and settings.

### Choose one download

You’ll need an **Apple Silicon Mac**, **macOS 14 or later** and **ARM64 Java 25 or later**. Pick the row that matches your Minecraft version.

| Minecraft | MacLuma | Fabric Loader | Required mods |
| --- | --- | --- | --- |
| **26.4** | [26.4 JAR](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-mc26.4-1.0.0.jar) | 0.20.1+ | [Sodium 0.9.4](https://modrinth.com/mod/sodium/version/Q5eO2uNw) and [Fabric API 0.169.2](https://modrinth.com/mod/fabric-api/version/6dNjdXKe) |
| 26.3 | [26.3 JAR](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-mc26.3-1.0.0.jar) | 0.20.1+ | [Sodium 0.9.2](https://modrinth.com/mod/sodium/version/bAZQdGpg) |
| 26.2 | [26.2 JAR](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-mc26.2-1.0.0.jar) | 0.19.2+ | [Sodium 0.9.1](https://modrinth.com/mod/sodium/version/2Yom1N68) |

1. Install Fabric Loader. Remove Iris and any previous MacLuma or Metallum JAR from this instance.
2. Put the matching MacLuma JAR and required mods in the client’s `mods` folder. Launch Minecraft with **Prefer Metal** selected. Restart if you changed graphics backends.
3. Open **Options → MacLuma**. Try **Medium** quality and the **Natural** style first. Restart after changing quality presets. First launch and resource pack changes can take tens of seconds while shaders compile.

[Distant Horizons 3.4.1 and 3.5.0](https://github.com/SergeyWithNormalName/metallum/blob/v1.0.0/docs/DISTANT_HORIZONS.md) are optional on 26.4.

### Known limits

**Iris is incompatible with MacLuma.** Other third-party mods may be untested or unstable.

World-space reflections and indirect lighting are experimental. Reflections can lose detail near screen edges. Indirect light can take a moment to catch up after block changes, fast flight or teleportation. If moving entities leave trails, try **MetalFX Spatial**.

<!-- gallery:start -->

### In game

Captured in Minecraft Java 26.4 on an Apple M1 Pro during development. Several scenes were built for these screenshots. The worlds are separate from the mod. Select an image to open the original 2560 × 1440 PNG.

[![Glow berries and an amethyst geode reflected in a cave pool](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-geode.png)](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-geode.png)

| Two colors of firelight | Rain on the boardwalk |
| --- | --- |
| [![A campfire warms the tent while soul lanterns cast blue light on the dock](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-camp.png)](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-camp.png) | [![Village lanterns reflected in wet planks](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-rain.png)](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-rain.png) |

| The frozen inlet | Stained glass |
| --- | --- |
| [![A gate and lanterns mirrored in the ice](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-ice.png)](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-ice.png) | [![Colored light falls across the library floor](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-glass.png)](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-glass.png) |

| The windmill | Below the surface |
| --- | --- |
| [![Sunlight crosses the wheat field below the windmill](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-harvest.png)](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-harvest.png) | [![Sunbeams reach the sand between kelp fronds](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-kelp.png)](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-kelp.png) |

| The sunken gates | The Nether |
| --- | --- |
| [![Sea lanterns illuminate a submerged prismarine arcade](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-reef.png)](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-reef.png) | [![A lava fall separates the crimson and warped forests](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-nether.png)](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-nether.png) |

| The Ancient City | Winter lights |
| --- | --- |
| [![Soul lanterns and candles pick out the ruins in the deep dark](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-city.png)](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-city.png) | [![A decorated spruce between snow-covered cabins](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-snow.png)](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-snow.png) |

<!-- gallery:end -->

### Feedback

I’d love to hear how MacLuma runs on your Mac. [Bug reports](https://github.com/SergeyWithNormalName/metallum/issues), [pull requests](https://github.com/SergeyWithNormalName/metallum/pulls) and honest feedback are all welcome.

For bug reports, please include your chip, macOS version, game and mod versions, graphics settings and a screenshot. Remove personal details from logs before sharing.

MacLuma is an unofficial community fork of Metallum. It is not affiliated with Mojang or Microsoft.
