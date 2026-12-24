# HDR output

The **HDR** switch in MacLuma saves `auto` or `off` in
`config/metallum-hdr.properties`. Auto requests scene HDR when the display
reports EDR support. Off selects SDR. Restart Minecraft after changing the
switch. Appearance and style controls set highlight and bloom strength.

## Color and composition

HDR uses an extended-linear sRGB `RGBA16Float` Metal layer and an FP16 world
target. The configured mode and actual display headroom bound output.
Scene-linear preflight makes the supported raster stages agree on the world
target's color contract. The legacy raster adapter linearizes final
encoded shader output at the target boundary so fixed-function blending takes
place in linear RGB. Its shader-local texture, lightmap and fog math continues
to use Minecraft's encoded inputs. Preflight failure uses the compatible
fallback color contract for the scene.

Semantic emission carries supported sources into the HDR composition,
including Sodium terrain and fluids, luminous block materials and supported
entities and celestial effects. Depth and alpha constrain their bloom
contribution. The UI is held in a separate SDR target when admitted.
Presentation composes it over the resolved world output.

## Terrain light sources

Stock fire and campfire flames use reserved cutout codes `0x3f` (light 15)
and `0x37` (soul, light 10). Their encoded emission fields are identifiers.
The native shader uses the linear texture to lift the hot core while keeping
the colored edge. At unit style gain the nearby multipliers peak at 3.85 and
2.65. These are scene values, not display nits. The extra gain fades from
16 to 112 blocks. Generated partial masks still handle lit embers and torch
tips. The cutout shader limits additional reflected light on exact masks
to keep a nearby lava pool from blowing out a dim source. Explicit emissive
sidecars and LabPBR keep priority over the stock flame classifier.

Advanced terrain reserves `0x2f` for both parts of the stock cave vine,
with or without fruit. Leaves share a warm minimum response across the
whole vine. A bare vine requires the matching generated atlas entry and
emits just the base quad. Only fruit adds the `0xef` level-13 mask.
Picking the fruit leaves the leaf response intact. Gameplay light, GI
and shadow sources still follow the actual block state. Custom textures,
authored sidecars and LabPBR emission keep their own treatment.
Reflection meshes use the original half-alpha cutoff and zero base
emission. Check `testCaveVineBase`, `testGlowBerryMask`,
`testGlowBerryReflectionOverlay` and `validateLocalHighlights`.

When changing the carrier, check Sodium and vanilla metadata, the 26.4 patch,
both GLSL fallback adapters and `MetallumTerrainEmission.h`. Run
`terrainVertexValidation`, `emissiveTextureUnitTest`, `hdrUnitTest` and
`materialContractUnitTest`. Compare redstone and normal torches, both
fires, both campfires and lava in one scene at the same exposure.

F2 writes a conventional SDR screenshot. When the seeded GUI target is ready,
the screenshot includes the HUD and menus from that target. Developer
overrides are `metallum.hdr.mode` and `metallum.hdr.diagnosticPattern`.

See [Native Metal renderer](metal-renderer.md) and [LabPBR materials](LABPBR.md).
