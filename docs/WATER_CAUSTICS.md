# Water caustics

The Advanced terrain shader adds moving caustics to direct celestial diffuse
light on submerged terrain. It evaluates the [water style](VISUAL_STYLES.md)
wave field at the surface point projected along the refracted light ray.
World-space position and the shared material animation clock align caustics
with surface waves. Depth extinction, receiver orientation and the style's
caustic strength bound the result.

## Receiver data and shading

Vanilla and Sodium mesh adapters encode a submerged tag and bounded water depth
of 1–63 blocks. The native decoder exposes the same material/depth contract to
the fragment, so submerged terrain can receive caustics when viewed from
above the surface. An underwater camera can supply the local water surface
elevation for a receiver whose vertex data has no depth. The effect requires a
valid projection, positive effective depth and directional light.

`MetallumTerrainWater.h` implements the native wave lookup, refraction and
caustic gain. `MetallumTerrainEnvironment.h` composes the gain with cloud
transmittance and directional lighting. The terrain cascade follows the
water-aware shadow policy for submerged receivers. Caustic gain applies in the
receiver shader while ambient, local lights and emission follow their own
contracts.

The environment packet carries the animation clock and water height in
`materialWeatherAndTime.zw`. Update the metadata producer and decoder together
if changing how water tags are packed. See [Terrain shader ABI](terrain-shader-abi.md)
and [Celestial God Rays](GOD_RAYS.md) for underwater shafts.

The focused regression tasks are `waterCausticsUnitTest` and
`waterCausticsLightingUnitTest`. Check compatible water styles from above and
below the surface, including shore geometry and moving cloud shadow.
