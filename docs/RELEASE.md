## MacLuma 1.0.0 for Apple Silicon

Follow the lanterns across a frozen inlet, watch sunlight reach the seabed, or place a torch and see its light spill onto the walls. MacLuma brings native Metal rendering to Minecraft Java Edition on Apple Silicon, with dynamic lighting, reflections, HDR and MetalFX scaling.

<!-- gallery:start -->

[![Floating candles beneath a bridge in a cherry grove](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-cherry.png)](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-cherry.png)

<!-- gallery:end -->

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

[Distant Horizons 3.4.1 and 3.5.0](https://github.com/SergeyWithNormalName/metallum/blob/v1.0.0/docs/DISTANT_HORIZONS.md) are optional on 26.4. With the Natural style, distant water now accounts for depth and viewing angle, keeping deep seafloors from showing through at the horizon.

### What to try

- **Walk from daylight into a cave.** High and Ultra enable indirect lighting. Watch the color from nearby lights spread across stone.
- **Fly along a shoreline.** Hybrid reflections combine visible detail with world geometry. Try the same view at sunset and after dark.
- **Stand under the trees.** Adjust light shafts with God Rays and choose which light sources shine through leaves. Heat Haze adds shimmer over fire, lit campfires and exposed lava from Medium up.
- **Find your preferred look.** Change visual style independently of quality. MetalFX scales the scene while the interface stays sharp. HDR highlights require an EDR display.

### Known limits

World-space reflections and indirect lighting are experimental. Reflections can lose detail near screen edges. Indirect light can take a moment to catch up after edits, fast flight or teleportation. To disable it, turn off **Indirect Lighting** and restart. If moving entities leave trails, try **MetalFX Spatial**.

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

[Report a problem](https://github.com/SergeyWithNormalName/metallum/issues) with your chip, macOS, game and mod versions, settings and a screenshot. Remove personal details from logs before sharing.

MacLuma is a community fork of [Metallum by Kokodio](https://github.com/kokodio/metallum). Unofficial Minecraft mod, unaffiliated with Mojang or Microsoft.
