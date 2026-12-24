## MacLuma 1.0.0 for Apple Silicon

A campfire lights the birches on the shore. Across the lake, the last light of sunset fades from the water. MacLuma brings dynamic lighting, reflections, shadows and MetalFX scaling to Minecraft Java Edition through a native Metal renderer.

### Choose one download

Use an **Apple Silicon Mac**, **macOS 14 or later** and **ARM64 Java 25**. Choose your Minecraft version and install Fabric Loader and the required mods in the same row.

| Minecraft | MacLuma | Fabric Loader | Required mods |
| --- | --- | --- | --- |
| **26.4** | [26.4 JAR](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-mc26.4-1.0.0.jar) | 0.20.1+ | [Sodium 0.9.4](https://modrinth.com/mod/sodium/version/Q5eO2uNw) and [Fabric API 0.169.2](https://modrinth.com/mod/fabric-api/version/6dNjdXKe) |
| 26.3 | [26.3 JAR](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-mc26.3-1.0.0.jar) | 0.20.1+ | [Sodium 0.9.2](https://modrinth.com/mod/sodium/version/bAZQdGpg) |
| 26.2 | [26.2 JAR](https://github.com/SergeyWithNormalName/metallum/releases/download/v1.0.0/macluma-mc26.2-1.0.0.jar) | 0.19.2+ | [Sodium 0.9.1](https://modrinth.com/mod/sodium/version/2Yom1N68) |

1. Remove older MacLuma or Metallum JARs and Iris from this instance. Put the matching MacLuma JAR and required mods in the client’s `mods` folder.
2. Launch Minecraft. The first launch can take longer while shaders compile. If you previously used OpenGL or Vulkan, select **Prefer Metal** and restart.
3. Start with **Medium** and **Natural** in **Options → MacLuma**. Restart after changing quality presets. [Distant Horizons 3.4.1](https://github.com/SergeyWithNormalName/metallum/blob/v1.0.0/docs/DISTANT_HORIZONS.md) is optional on 26.4.

### What to try

- **At the water’s edge.** Hybrid reflections combine screen detail with world geometry. This build smooths the transition as you fly along a shore and keeps the lake visible behind waterfalls.
- **In the forest.** Adjust shafts of sunlight and moonlight with God Rays. Choose whether foliage transmits sunlight alone or light from nearby sources too.
- **Underground.** High and Ultra add indirect light. Watch how glow berries light the stone around them. Heat Haze adds a shimmer above fire, lit campfires and exposed lava from Medium up.
- **Across the same landscape.** Switch between Vanilla, Natural, Pearl Mist and Amber without changing quality. HDR highlights require an EDR display.

### Known limits

World-space reflections and indirect lighting are experimental. Reflections can lose detail near screen edges. Indirect light can take time to settle after teleporting or flying quickly. To disable it, turn off **Indirect Lighting** and restart. If moving entities leave trails, try **MetalFX Spatial**.

[Report a problem](https://github.com/SergeyWithNormalName/metallum/issues) with your chip, macOS, game and mod versions, settings and a screenshot. Remove personal details from logs before sharing.

MacLuma is a community fork of [Metallum by Kokodio](https://github.com/kokodio/metallum). Unofficial Minecraft mod, unaffiliated with Mojang or Microsoft.
