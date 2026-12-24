# Visual styles and graphics settings

MacLuma offers four looks in both selectors. The editor uses the same
[bundled definitions](../src/main/resources/assets/metallum/styles/).

| Style | Stored ID | Character |
| --- | --- | --- |
| Vanilla | `vanilla` | Original block colors, clear distance and classic water |
| Natural | `realism` | Cool daylight, warm sunsets, restrained aerial perspective and rippled water |
| Pearl Mist | `twilight` | Soft diffuse light, pale layered silhouettes, calm water and gentle wind |
| Amber | `painterly` | Golden light, coral sunsets, violet nights and stronger wind |

New profiles start on Natural. A bare legacy `natural` selection also opens
as Natural. The original `metallum:natural` definition remains available for
inheritance and saved customizations, outside the picker.

## Mist

**Atmosphere → Mist density** sets the spherical fog range in open air.
The JSON field `atmosphere.mistDensity` ranges from 0 to 1. Zero leaves
the ordinary distance and weather controls in charge. At full daylight
with open sky at sea level the end distance is 92 blocks divided by density.
Fog onset also responds to the fog start slider. Mist recedes at dusk and
in sheltered areas. It cannot extend a shorter environmental fog limit.

The Distant Horizons composite uses the same extracted fog color and
range after texturing and ambient occlusion, before blending with nearby
terrain. The composite also attenuates reflected distant detail. The
original coverage and depth remain intact.

## Settings ownership

A style sets artistic values for celestial light, fog, water, clouds, surface
response and post-processing. Graphics quality sets lighting budgets and
feature requests. Quality also selects the upscaler. HDR output is independent.
The [Backlit Foliage](LABPBR.md) mode in Graphics Quality takes effect
after restart. Its strength in the style editor updates live. Setting
strength to zero skips transmission without changing the selected mode.

| Graphics quality | Lighting budget | Global Illumination | Reflections | God Rays | Dynamic shadows | Backlit Foliage |
| --- | --- | --- | --- | --- | --- | --- |
| Low | Performance | Off | Off | Sun and Moon | Off | Off |
| Medium | Balanced | Off | All Surfaces · Hybrid | Sun and Moon | On | Sun Only |
| High | High | Dynamic | All Surfaces · Hybrid | Sun and Moon | On | All Sources |
| Ultra | Ultra | Dynamic | All Surfaces · Hybrid | Sun, Moon and local sources | On | All Sources |

`GraphicsPreset` applies these values and enables Improved Lighting. Both
menus derive the label from the configured features. A combination outside
the table displays Custom. Older Performance and Balanced IDs map to Low
and Medium. Existing files retain explicit choices, including reflections
Off. Reapply a tier to adopt its updated settings. A fresh profile starts
at Medium.

For a first try, choose Low on base M1/M2, Medium on M1 Pro, High on
M2 Pro or faster, and Ultra on recent high-end or Max chips. These are
starting points. Only the M1 Pro was measured for this change. Check
the actual scene and output resolution before adjusting quality.
Changing tiers preserves style. Low uses Spatial and the other tiers use Temporal.

## Plant sway

**Basic → Basic effects → Plant sway strength** controls crossed plants
on the native terrain path. The style JSON field `lighting.plantSwayStrength`
inherits from the parent and defaults to 1. Values range from 0 (still)
to 2 (twice the default displacement). Rain increases the amplitude.
Sway fades smoothly between 8 and 22 blocks. The Temporal reactive mask
uses the same fade so distant blades can accumulate stable samples. Tall
plants share a moving seam.
The roots remain fixed. The shadow pass uses the same wind when the
terrain cache refreshes. Changing the strength invalidates that cache.

## Profile lifecycle

`VisualStyleRegistry` and `VisualStyleJsonCodec` load validated style definitions.
`VisualStyleRuntime` owns the active profile. `StyleContextBlender` resolves
contextual overrides for caves, water, the Nether and the End when present.
Render consumers read the resolved frame profile.

`StyleEditSession` owns the draft and preview. It captures the current applied
state for restoration and publishes changes when the user applies them. Style
changes signal `VISUAL_STYLE_CHANGE` to temporal consumers. Preserve the
distinction between a temporary preview and a saved appearance when adding
controls. The controls and parameter limits live in `StyleParameterRegistry`.

The base style is persisted by `RendererConfig`. `AppearancePresetStore` owns
`metallum-appearance-presets.properties` and the named appearance slots. Older
slots without an explicit thin-SSS strength inherit the global strength.
Saving a slot explicitly can pin that value.

## Rendering

Celestial color and directional intensity have separate controls. A new moon
can reduce Natural’s directional moonlight to zero while retaining its sky and
ambient illumination. Subsystems consume the resolved Water settings for
surface motion, refraction, caustics and the visible sky reflection. Reflection
coverage is still determined by the graphics setting. See
[Reflections](REFLECTIONS_RANGE.md), [Water caustics](WATER_CAUSTICS.md) and
[LabPBR](LABPBR.md).

Native enhanced water uses only 12% of the wave slope for the broad sky
gradient and its Fresnel response. Surface distortion, caustics and traced
scene directions retain their own settings. Natural keeps the biome tint
visible through a slightly weaker sky contribution and lower transmission.

Above water, shore optics treat clear depth as a missing bed. At the end
of the opaque terrain mesh, only the surface and in-scattered light remain.
Underwater, clear depth still admits the sky through the surface.

Surface Distortion also controls the animated refraction on vertical faces
using the flowing-water sprite. It uses the existing opaque color and depth
snapshot. Depth checks cover the entire filter footprint at the displaced
position. The effect fades near the camera, at grazing angles, at the
screen edge and in the distance.
