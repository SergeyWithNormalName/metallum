# Reflections and water transmission

Open **Graphics Quality → Reflections**. Choose **Off**, **SSR**, **Geometry**
or **Hybrid**. Enable **Reflections on all surfaces** to include eligible glass, ice,
wet terrain and metals alongside water.

| Preset | Technology | Surfaces | SSR quality | Geometry limit |
| --- | --- | --- | --- | --- |
| Low | Off | None | Inactive | Inactive |
| Medium | Hybrid | All | Medium | 96 blocks |
| High | Hybrid | All | High | 96 blocks |
| Ultra | Hybrid | All | Ultra | 96 blocks |

SSR only sees the captured scene. Geometry uses resident terrain and
models, including objects outside the view. It skips the screen trace
and its depth pyramid. Hybrid combines both sources. Missing coverage
falls back to the material's environment. No mode needs a fixed water plane.

SSR quality is available for SSR and Hybrid. Geometry distance is available
for Geometry and Hybrid. Choose 32, 64 or 96 blocks along a ray. Hits fade
in the last quarter of the interval. Field boundaries can limit this distance
earlier. Changing distance preserves the field size, source detail and SSR
range. Disabled controls retain their values. The menu marks changes that
require a restart, including enabling capture or changing its startup layout.

Enabled modes share the same receiver pipeline (`water_reflection_mode=hybrid`).
In `metallum-reflections.properties`, `reflection_scope` encodes source
and surfaces together. The water/all pairs are `water_ssr`/`all_ssr`,
`water_geometry`/`all_geometry` and `water_only`/`all` for Hybrid.
Old enabled profiles without a scope retain hybrid water. Explicit
`water_reflection_mode=off` takes precedence over the saved scope.
For enabled profiles the first load fills missing `ssr_quality` from the lighting preset. Missing `geometry_distance`
keeps the full 96-block limit.

With **Off**, enhanced water keeps the style's sky gradient, sunset
and night absorption. The shader reads the existing environment packet
and evaluates the gradient at a smoothed wave normal. Underwater views,
closed sky and zero sky strength suppress this response. Distant water
uses the corresponding vertex color. This needs no reflection receivers,
screen tracing, world queries, star samples or cloud capture. Transmission
may independently require scene color and depth.

## Local highlights

The material pass tests the reflected direction against a small box
aligned with the world axes. The box is one block wide for solid emitters,
0.375 blocks for lanterns and 0.17 for torch flames. Wall torches use
the mounting direction to place the highlight at the flame. These are
approximate light shapes. They do not replace the geometry captured for
reflections or change shadow origins.

On metal and wet terrain, the box defines the center and size of a
soft highlight. A rounded core preserves the scale of the source, and
a narrower streak follows a surface axis projected perpendicular to
the reflected ray. Metal uses a horizontal grain along walls and world X
on floors and ceilings. Wet surfaces use the plane of incidence. When
the view aligns with the axis, the streak shortens smoothly. Roughness
and distance spread the light and reduce its peak. Selecting all-surface
reflections lowers the analytic peak to keep the reflected texture visible.
The shader uses the selected mode consistently across screen and geometry
hits so changes in coverage do not switch the highlight strength.

The clustered shader checks visibility for one dominant candidate per
fragment. It requires a completed or retained local shadow result.
Indoor metal can receive this light even when the sky is fully blocked.
Wet terrain uses the existing wetness and roughness response. An
unclassified source gets no analytic highlight. Its mesh can still
appear in the reflection.

## Hybrid and Geometry

[SsrQuality](../src/main/java/com/metallum/client/lighting/reflection/SsrQuality.java)
selects a stable receiver grid even when water enters or leaves the view.
The row targets are 450, 540, 576 and 648. Each tier has proportional
bounds and caps its row target by the equivalent of 1280 columns on wide
displays. Scene depth stays at internal render resolution. Geometry-only
uses the lighting preset's grid, independent of the disabled SSR control.
Resolution changes reuse immutable pipelines on the same device.

In Hybrid, water queries known world geometry first. The field scrolls in
16-block steps. For on-screen terrain, the blend toward reliable SSR
color is radial around the eye. It spans the outer half of the guaranteed
horizontal radius, capped at 16 blocks. The default field blends from 48
to 64 blocks. Equal-distance hits along a diagonal and along an axis
get the same weight, independent of where the ray first touches water. A screen miss keeps the world hit. Screen color never reduces world
coverage. Other materials can use SSR first, with world queries on misses,
incomplete hits and possible foreground model intersections.

The traversal directory stores its half-width in blocks at `directory[1].z`.
The world pass can place a positive blend weight in the existing distance
texture between classification and tracing. The screen pass replaces that
weight with a real distance or zero before compaction. Negative values still
mark ineligible receivers. Geometry-only bypasses the handoff.

Dense terrain can fill the 192 MiB section cache. Under pressure, off-field
preloads yield first. A closer indexed section can then displace strictly
farther terrain. The displaced surface stays unknown until recaptured.
Moving the field, editing the mesh or freeing sufficient reclaimable space
allows another attempt. The GPU reuses superseded section storage only
after its last submit completes. Neither cache changes the selected ray range.

When a traversal page cannot fit in one GPU range, its BVH and vertex positions
stay together. Material records can occupy separate ranges in the same arena.
The traversal header uses a negative value in `page[1].z` for the negative
base-2 logarithm of the records per chunk. The unused local coverage mask
then stores signed offsets from the page start in units of 16 bytes. The
directory owns coverage. All ranges share the page's submission lifetime.
If any range fails to fit, the allocator returns the whole reservation and
the missing geometry still follows the unknown-coverage rule.

When a world hit projects onto the screen, four depth-tested samples
supply its color. Unmatched area uses the shaded world hit. At a vertical
bank less than a few source pixels above water, prefer the intersected
side face to a raster sample that can include a sunlit top. The projected
hit and the water screen ray share bilinear radiance sampling and correct
only the difference between the direct and reflected fog paths. The final
water resolve keeps linear vertical weights for narrow shorelines.

For both terrain page capture and mesh snapshots, use the accepted
Sodium render pass to set triangle coverage. SOLID has no alpha test.
CUTOUT rejects atlas alpha below 0.5 and continues the same ray, matching
the terrain raster. Surface and emission tags can repurpose the material
bits that originally encoded Sodium's cutoff.

During color filtering, only matching depths supply radiance. Coverage
counts all samples with geometry, including a bank behind thin grass.
A confirmed water hit keeps that coverage without a second attenuation
from adjacent rays. A transparent cutout or emissive overlay cannot
terminate the terrain search on behalf of its base.

When a hit leaves the screen, a terrain emission mask can still light
its physical surface. The page query retains the nearest overlay and
checks all three ordered vertices against the winning face before
sampling its alpha and HDR color. The offscreen shader reads the same
emission style scale as terrain. Layered cutouts with multiple masks
in one page may still lose a farther mask. The underlying surface
retains its own color and depth.

Hybrid traces eligible screen-space surfaces against the current opaque scene
and Hi-Z depth hierarchy. Water can also use near-world source pages and
distant screen-space continuation. The reflection result is depth- and
receiver-validated before shading. Analytic environment color fills uncovered
or low-confidence parts of the reflection. Screen hits are limited to content
visible in the captured opaque scene. While world geometry is unavailable,
the screen-only resolve fills gaps between compatible water hits. It skips
occluded pixels and non-water receivers. If the center of a reduced water
sample is hidden, check the other three full-resolution depths in its 2×2
footprint. This retains water seen through gaps in grass. The full-resolution
terrain depth test still hides the water behind each blade. A negative alpha
denotes occlusion, zero denotes a traced miss. Run
`./gradlew hybridWaterSsrValidation` to check partial occlusion, low banks,
the mixed ice/water boundary, partial tiles and SDR material coverage.

RGBA8 and FP16 use the same eligible opaque receiver kinds. SDR still
clamps the result to the attachment range.
Each ray starts at its own receiver and uses its optical normal. Without
DH the screen-space limits are 224 blocks for water and 128 for the other
materials. On 26.4, the same Hi-Z traversal can reach 480 blocks for all
receivers when [DH depth](DISTANT_HORIZONS.md#reflected-lods-on-264) is
available. Visibility falls over the final quarter of the ray. Fog,
screen boundaries and the step budget can limit coverage earlier.
[DH water](DISTANT_HORIZONS.md#distant-water-receivers) uses a bounded
screen-space trace against the LOD inputs during composition. Neither
trace requires a configured water height or a mirrored camera.

Water uses the same filtered ray direction for screen and world hits.
At grazing angles a pixel covers a long strip of water. The ray blends the
wave normal toward world up as this footprint grows so adjacent samples
keep the reflected shoreline together. Close, steep views retain the wave
slope. Refraction and caustics use their own unmodified inputs.

The model capture budget is 256 triangles per model.
Overflow discards that capture while continuing the original draw.

For Sodium batches with only verified water vertices, Advanced can use
a dedicated water pipeline. Temporal uses a separate key to retain the
reactive mask and programmable blending. Unknown or mixed batches and
unavailable specializations use the general translucent shader.

After a capture or resolve failure, the affected path skips 30 eligible
attempts and then 120 after a second failure. A third consecutive failure
suspends retries until the context changes. A successful operation resets
its own budget. The scene, model and reduced capture paths track failures
separately.

Standalone Geometry is available with
`-Dmetallum.water_reflection_mode=geometry`. It uses the full accepted-source
detail profile by default. The section-snapped field defaults to **128 blocks
wide and 64 blocks tall**. The 256-block traversal ceiling is an upper bound.
Field edges and cells without known source coverage can terminate a ray
sooner. Certified empty cells can hand off to screen-space continuation.

Geometry sources preserve canonical positions, atlas coordinates, tint and
light at section upload. Only known physical air can certify an empty cell.
World, atlas and device changes invalidate incompatible packets. During a
regional edit, the most recent acknowledged same-world packet can remain
visible as display-only while rebuilding. It cannot certify current source
coverage or GI occlusion. The replacement is published after its matching GPU
upload is acknowledged, and GPU storage follows submission completion.

## Water optics

The active style supplies water motion, transmission, caustics and sky
reflection values. Refraction can sample a same-frame opaque color/depth
snapshot. A depth-aware gather rejects foreground samples near the water plane;
other translucent layers rendered later are outside the snapshot. Atlas
warping uses the same world-anchored waves, with the original UVs as a fallback
for unsafe footprints. The style's **Sky Reflection** control scales sky and
stars and can alter water-body response under a dark sky.

Terrain and Distant Horizons share the incident sky from `WaterSkyRadiance`.
It softens bright sky channels using the current diffuse sky irradiance,
before the view-dependent Fresnel response. The sunset fan can retain
saturated RGB as its visible area shrinks. `waterHorizonWeight()` squares
its alpha to approximate that fade. The water shaders use the weight
directly. Clouds still use the original alpha. Check both the bright
sunset and the last sliver of red above the horizon before midnight.

## Startup diagnostics

| JVM property | Default | Use |
| --- | --- | --- |
| `metallum.geometryReflection.profile` | `full` | Full detail. `off` selects the compact original field. `simplified` selects experimental coarsening. |
| `metallum.geometryReflection.farFieldHalfSections` | `4` in a fresh profile | `2`, `4`, `6`, or `8` yields 64, 128, 192 or 256 blocks across. Otherwise uses saved `geometry_field_width`. |
| `metallum.geometryReflection.farVoxelProxy` | `false` | Optional surface-box proxy under the experimental simplified profile. |
| `metallum.geometryReflection.planarBase` | `false` | Optional mirrored opaque/cutout terrain capture for standalone Geometry at sea level. |
| `metallum.reflection.water.distantSsr` | `true` | Enables the paged standalone Geometry continuation when coverage permits. |
| `metallum.geometryReflection.waterTextureWarp` | `true` | Controls animated water atlas warp. |
| `metallum.geometryReflection.waterRefraction` | `true` | Controls above-water scene transmission. |
| `metallum.waterReflection.stars` | `true` | Includes stars in the reflected water sky. |

Keep Off authoritative in saved settings, and preserve Full detail and disabled
proxy as the default Geometry contract. See [Terrain shader ABI](terrain-shader-abi.md)
and [Water caustics](WATER_CAUSTICS.md).
