## MacLuma 1.0.0 for Apple Silicon

**Native Metal rendering for Minecraft Java Edition on Apple Silicon.** MacLuma adds dynamic lighting, reflections, shadows and MetalFX scaling.

<!-- gallery:start -->

A campfire lights the striped tent. A blue soul lantern hangs over the dock at sunset.

![A campfire beside a striped tent and a blue soul lantern on the dock](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-camp.png)

[Firelight and a soul lantern · 2560 × 1440](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-camp.png)

<!-- gallery:end -->

### Choose one download

Use an **Apple Silicon Mac**, **macOS 14 or later** and **ARM64 Java 25**. Choose your Minecraft version and install Fabric Loader and the required mods in the same row.

| Minecraft | MacLuma | Fabric Loader | Required mods |
| --- | --- | --- | --- |
| **26.4** | [26.4 JAR](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-mc26.4-1.0.0.jar) | 0.20.1+ | [Sodium 0.9.4](https://modrinth.com/mod/sodium/version/Q5eO2uNw) and [Fabric API 0.169.2](https://modrinth.com/mod/fabric-api/version/6dNjdXKe) |
| 26.3 | [26.3 JAR](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-mc26.3-1.0.0.jar) | 0.20.1+ | [Sodium 0.9.2](https://modrinth.com/mod/sodium/version/bAZQdGpg) |
| 26.2 | [26.2 JAR](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-mc26.2-1.0.0.jar) | 0.19.2+ | [Sodium 0.9.1](https://modrinth.com/mod/sodium/version/2Yom1N68) |

1. Remove older MacLuma or Metallum JARs and Iris from this instance. Put the matching MacLuma JAR and required mods in the client’s `mods` folder.
2. Launch Minecraft. Shader compilation and MetalFX setup can take tens of seconds on first launch. Changing resource packs can trigger another round of shader compilation. If you previously used OpenGL or Vulkan, select **Prefer Metal** and restart.
3. Start with **Medium** and **Natural** in **Options → MacLuma**. Restart after changing quality presets. On 26.4 you can also install [Distant Horizons 3.4.1 or 3.5.0](https://github.com/SergeyWithNormalName/metallum/blob/v1.0.0/docs/DISTANT_HORIZONS.md).

### What to try

- **At the water’s edge.** Hybrid reflections combine screen detail with world geometry. This build smooths the transition as you fly along a shore and keeps the lake visible behind waterfalls.
- **In the forest.** Adjust shafts of sunlight and moonlight with God Rays. Choose whether foliage transmits sunlight alone or light from nearby sources too.
- **Underground.** High and Ultra add indirect light. Watch how glow berries light the stone around them. Heat Haze adds a shimmer above fire, lit campfires and exposed lava from Medium up.
- **Across the same landscape.** Switch between Vanilla, Natural, Pearl Mist and Amber without changing quality. HDR highlights require an EDR display.

### Known limits

World-space reflections and indirect lighting are experimental. Reflections can lose detail near screen edges. Indirect light can take a moment to update when you place or remove a light source, fly quickly or teleport. To disable it, turn off **Indirect Lighting** and restart. If moving entities leave trails, try **MetalFX Spatial**.

<!-- gallery:start -->

### In game

Captured in Minecraft Java 26.4 on an Apple M1 Pro at 2560 × 1440 with the Natural style. These are unedited in-game screenshots. We built several scenes for this gallery, including the camp, geode and shrine. The worlds are separate from the mod.

![A geode beneath the glow berries](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-geode.png)

[A geode beneath the glow berries · 2560 × 1440](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-geode.png)

![Lanterns on a frozen inlet](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-ice.png)

[Lanterns on a frozen inlet · 2560 × 1440](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-ice.png)

![Sunset between two shores](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-birches.png)

[Sunset between two shores · 2560 × 1440](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-birches.png)

![One gold ingot. Do you remember what happens next?](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-oracle.png)

[One gold ingot. Do you remember what happens next? · 2560 × 1440](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-oracle.png)

![Candlelight in the enchantment hall](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-library.png)

[Candlelight in the enchantment hall · 2560 × 1440](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-library.png)

![Floating candles under the cherry trees](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-cherry.png)

[Floating candles under the cherry trees · 2560 × 1440](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-cherry.png)

![A sunken arcade on the coral reef](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-reef.png)

[A sunken arcade on the coral reef · 2560 × 1440](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-reef.png)

![Beyond the wheat fields](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-harvest.png)

[Beyond the wheat fields · 2560 × 1440](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-harvest.png)

![The blade beyond the lava](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-forge.png)

[The blade beyond the lava · 2560 × 1440](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-forge.png)

![The first lights of winter](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-snow.png)

[The first lights of winter · 2560 × 1440](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-snow.png)

The stone idol is our tribute to [The Temple of Notch by disco_](https://www.planetminecraft.com/project/the-shrine-of-notch/).

<!-- gallery:end -->

[Report a problem](https://github.com/SergeyWithNormalName/metallum/issues) with your chip, macOS, game and mod versions, settings and a screenshot. Remove personal details from logs before sharing.

MacLuma is a community fork of [Metallum by Kokodio](https://github.com/kokodio/metallum). Unofficial Minecraft mod, unaffiliated with Mojang or Microsoft.
