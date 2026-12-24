# Celestial God Rays

Graphics settings select Off, Sun and Moon, or Sun, Moon and local emitters.
All four presets request celestial rays. Ultra also requests local rays.
`GodRaysMode` saves the respective preferences and refreshes the active device.
A valid JVM override `-Dmetallum.experimental.godRays.celestial=true` or
`false` takes priority over the saved celestial preference.

## Frame inputs and integration

`MetalDevice.captureGodRayWorldScene` takes a depth snapshot for the matching
world frame and in-flight slot, before first-person or UI depth writes can
affect the endpoints. The celestial renderer requires an FP16 scene and a valid
same-submission solar shadow frame.

On 26.4, classic transparency writes glass depth before that snapshot.
When the main camera is in air and a visible section may contain glass,
draw celestial shafts once against opaque depth after reflection capture
and before clouds and transparent terrain. The glass draw then applies its
own tint and coverage. Only a successful draw suppresses the later celestial
pass for that submission. Local emitters keep the pre-hand snapshot.
Check clear glass, stained glass and panes against an open view and a solid
wall, including with reflections off.

`GodRayCelestialPrototypeRenderer` reconstructs world-space rays from
reverse-Z depth and the frame's inverse projection and view transforms.
`metallum_god_ray_celestial_integrate_fs` marches a bounded segment with
world-anchored sample phase and evaluates cascade visibility along it.
Each shadow lookup averages the four depth comparisons in a 2×2 footprint
with equal weights. The foliage caster reserves one texel in each such
footprint for light transmission. When looking nearly along the sunlight,
bilinear weights made this pattern visible as diagonal bands across the
air. Equal weights retain the opening while still testing any solid blocker
behind it. The same visibility helper serves the underwater shafts.
Run `./gradlew localRayTemporalReactiveValidation` to check the repeating
mask at 16 sampling positions against open sky and opaque controls.

The reduced-resolution FP16 output stores radiance and the integration endpoint.
`metallum_god_ray_celestial_composite_fs` uses full-resolution depth to weight
nearby samples. If the four nearest taps lack depth agreement, a bounded
neighbor search uses only taps with sufficiently similar endpoints. The final
pass adds radiance to the world scene before UI composition.

Underwater, the renderer can project a caustic shaft field. This path uses the
water style's caustic strength and is gated by depth below the surface and
weather. `UnderwaterIceOcclusion` supplies a bounded one-bit-per-column mask of
ice at the shaft entry plane.

For the static-emitter path, see [Local God Rays](GOD_RAYS_LOCAL_SOURCES.md).
For caustics projected on terrain, see [Water caustics](WATER_CAUSTICS.md).
