# Distant Horizons on Metal

## Playing

Use Distant Horizons 3.5.0 or [3.4.1 for 26.4](https://modrinth.com/mod/distanthorizons/version/6z84fgxm)
alongside the [26.4 dependencies](../README.md#compatibility-and-getting-started).
DH is optional and distributed separately. Keep the rendering engine at
`AUTO`. The log should report `BLAZE_3D`, even when the API name is
`UNKNOWN`. MacLuma keeps its Metal backend identity.

Start with 8 full-detail chunks, DH radius 96, three DH workers, textured
LODs, double-pass fade and DH antialiasing enabled. The M1 Pro test profile
disables DH SSAO. For a softer horizon with that radius it uses
exponential-squared fog starting at 0.12 with density 1.95. These are profile choices, never forced by the mod.
Simulation distance is independent. DH builds a local cache over time.
Unexplored landscapes can fill in gradually. A higher radius increases
generation, memory and GPU work. Compare against full chunks at a longer
view distance and also against the same short distance without DH.

## Clouds

Use the Minecraft cloud setting in the Overworld. Choose **Fancy** for
MacLuma's stepped mesh or **Off** for clear skies. On an existing profile
where DH has already saved Off, select Fancy once. The mod leaves the
stored choice alone.

On DH 3.4.1 and 3.5.0 the [options hook](../src/main/java/com/metallum/mixin/render/DistantCloudOptionsMixin.java)
prevents the automatic reset of that option. Other DH startup changes
still run. The [layer hook](../src/main/java/com/metallum/mixin/render/DistantCloudLayerMixin.java)
skips registration of DH's Overworld cloud boxes. Other dimension entries
in DH's cloud list are untouched.

* [DistantCloudDepth](../src/main/java/com/metallum/client/metal/render/DistantCloudDepth.java)
  rejects cloud fragments behind LODs, including when vanilla fade is
  disabled. The styled cloud fragment reads DH depth and its 88-byte
  composite packet at fragment texture 6 and buffer 6. Compare distances
  in homogeneous coordinates. Borrow the current submission's resources
  only for the matching depth attachment, size and backing. Reflections
  and missing depth use a 1×1 sentinel. No extra render pass.
* The later vanilla fade also sees cloud depth in the main target.
  It used to replace clouds viewed from above with the ground behind
  them. Compare both reconstructed distances. The normal blend holds
  for differences up to 8 blocks and falls to zero for a foreground
  surface 24 or more blocks ahead of the LOD. This also protects other
  separated foreground surfaces. The two raw depth values have different
  projections and cannot be compared directly.

On 26.4, when glass may be visible in air, run the pending DH composite
before clouds even on dry terrain. Draw clouds before classic transparency
so window depth cannot reject the sky. Glass visibility is independent of
the reflection scope. Underwater, draw clouds before water capture and use
the atmospheric cloud range capped by the cloud distance setting. Keep
water fog on the submerged segment. On 26.4 the cloud palette carries
the sky color and a submerged flag. Reduce cloud contrast to 6% against
the fogged sky and bound the HDR difference. Leave alpha unchanged so
the solar disk stays occluded. Check that a cloud covering the sun
above water still covers it below, then disable clouds to reveal the disk.

Check the same view with and without DH, fly above and through the cloud
deck, look toward a mountain, and toggle clouds off. Verify both NONE
and DOUBLE_PASS. Keep the underwater cloud fog and cave sky rules intact.

## Color and light

* DH owns mesh generation, culling, LOD textures, depth, temporal filtering
  and fog. Its RGBA8 color attachment also receives Minecraft sky draws.
  MetalDevice keeps this target encoded. The vanilla fade intermediate
  carries the combined scene in FP16, adding four bytes per pixel to that
  texture. The texture checks require the mod, the exact label and a
  single-layer, single-mip RGBA8 render attachment.
* DH 3.4.1 recreates both TAA color targets when the render size changes
  and immediately reads one as history. Queue a transparent black clear at
  allocation for `dh_taa_color_a` and `dh_taa_color_b`. The shader treats
  black RGB as missing history and uses the current color and coverage.
  The first write can consume the pending clear as a load action. Never
  clear valid history on subsequent frames. Check the first frames after
  both 50% → 55% and 55% → 50% Spatial transitions with DH AA enabled.
  Look for a magenta fringe on the skyline and its reflection.
* [DistantHorizonsShaders](../src/main/java/com/metallum/client/hdr/DistantHorizonsShaders.java)
  recognizes the two depth conventions, vanilla fade and copy by shader pair
  and pipeline. For a linear scene, decode only the DH color sample, keep
  coverage and preserve the existing combined world. A copy between DH
  scratch targets must never promote either to a linear scene.
* For the recognized 3.4.1 double-pass shader, the crossfade starts at
  84% of the supplied start and ends at 90% of the supplied end. In Advanced,
  [DistantHorizonsFade](../src/main/java/com/metallum/client/metal/render/DistantHorizonsFade.java)
  checks the live fade mode. Only for `DOUBLE_PASS` does the Blaze terrain
  draw skip the redundant 4×4 Bayer discard. Otherwise a grid shows through
  the blend on bright shores. Other modes and missing configuration access
  keep DH's choice. Never rewrite the saved `ditherDhFade` setting.
  With empty Minecraft depth, the fade returns the combined RGB and zero
  alpha before reading DH depth. The full-detail interior skips the LOD
  color fetch and sRGB decode.
  Cloud rejection, no-coverage behavior and LOD-only mode remain intact.
  Other source layouts retain the ordinary color conversion where possible.
* [AtmosphereStylePolicy](../src/main/java/com/metallum/client/renderer/style/AtmosphereStylePolicy.java)
  repairs the inverted range left by DH's disabled-fog sentinel and the wrapped
  Minecraft render-end write. Do this before style clamping. Otherwise the last
  block of terrain becomes a bright moving ring. For transitions involving
  disabled fog, interpolate the fog ramps in slope/intercept space to avoid
  carrying an enormous air distance into the water.

## Temporal motion

The DH 3.4.1 reverse-Z composite writes color over empty Minecraft depth.
Treating that color as sky drops all camera translation. During vertical
flight MetalFX then samples old terrain at the wrong height.

The Metal render pass borrows the composite's D32 view and 88-byte
`compositeFragUniformBlock` slice for that submission and depth target.
The [temporal shader](../src/main/metal/MetallumTemporalDiagnostics.metal)
recovers reciprocal view depth from the DH inverse matrix and uses it to
reproject the Minecraft camera ray, including translation beyond the vanilla
far plane. DH 3.4.1 can multiply the whole inverse by a common factor
that varies with projection. Extract its scale along the camera axis before
using homogeneous W as reciprocal view depth. Reading W alone exaggerates
translation while leaving pure rotation apparently correct. The runtime
validation covers both normalized and scaled, rotated inverses.

Full chunks take priority. A clear DH sample still gets sky motion.
Missing bindings or a mismatched target, submission, size or buffer backing
use the ordinary motion path.

Keep the scaler's depth and history textures unchanged. Writing raw DH depth
there made foliage shimmer when a partially covered pixel alternated between
terrain and sky. Only the existing motion pass samples the extra texture.
With Temporal, the Blaze terrain renderer inherits Minecraft's jitter, so
skip the additional eight-phase offset. DH still applies its configured
edge filtering and sharpening. Other scaling modes keep DH's own jitter.

On upgrades, check `Temporal LOD motion active` in the log and run
`temporalDiagnosticRuntimeValidation`. Fly up and down over trees and
a shoreline, stop at each end and compare the same heights. Test fixed
40% and Balance separately, including a scale change and a return from a cave.

## Enclosed caves

Full chunks can end in the middle of a cave. A DH surface mesh with culled
caves cannot provide a trustworthy back wall. Without DH, the same missing
terrain exposes Minecraft's sky and distance fog.

[CaveHorizon](../src/main/java/com/metallum/client/renderer/style/CaveHorizon.java)
checks the Overworld sky light at the camera and samples roof height and sky
light in eight directions out to 64 blocks, including uphill openings.
It uses only loaded chunks and ignores block emission. An open sample or a
missing chunk keeps the horizon visible. This is a conservative estimate.
Narrow or distant skylights can fall between probes. Special fog, fluids,
and the built-in Vanilla style keep their normal behavior.

In an enclosed view, the extracted fog state carries the decision for that
frame. Full-detail terrain fades to a dark background over the last 22% of
the view distance. Sky and cloud draws are suppressed after lighting extraction.
The optional DH 3.4.1 hooks skip both LOD rendering and the independent fade
that could reuse the previous surface texture. Keep DH client maintenance
running and leave user settings, caches and world generation alone.

On DH upgrades, verify both LodRenderer entry points and ClientApi.renderFadePass.
Check a large enclosed cave at short and long view distances, with and without
DH. Look out of a tunnel with zero sky light at the camera, fly out onto the
surface, then return underground. Check for sky leaks, missing clouds and
stale LODs after each transition.

## Terrain lighting and water

[DistantHorizonsLighting](../src/main/java/com/metallum/client/metal/render/DistantHorizonsLighting.java)
adapts known opaque and transparent terrain vertex layouts. DH 3.4.1
passes attributes directly. DH 3.5.0 uses a vertex ID to decode quad
records. Use the decoded vertex's material, tint, normal index and light
byte in both terrain passes. Unknown layouts keep DH's lightmap.
On an upgrade verify the column builder descriptor and the reads of
`enableAntiAliasing` and `frameIndexMod8` before enabling the optional
mixins. Check `DH sun receiver active` as well as LOD motion. A working
depth composite alone does not verify lighting or shared jitter.

The DH 3.4.1
mesh writer packs sky light into bits 0–3 of the metadata and block light
into bits 4–7. Its shader names the two texture coordinates in the opposite
order. Check the writer whenever upgrading. The material byte distinguishes
leaves (1) and water (12) from other surfaces.

The [per-submit ring](../src/main/java/com/metallum/client/metal/render/DistantHorizonsResources.java)
has 512-byte slots and an immutable neutral slot. Vertex buffer 30 contains
six lit and six shaded face responses, the rebased world-relative shadow
matrix, cascade controls, sky, horizon, sun ray and height window origin.
The last ready sun cascade binds at vertex texture 15. The vertex shader
uses one filtered reverse-Z comparison within range, then fades out at
the same depth as terrain. With an 80-block Performance cutoff, the first
visible LOD can already be beyond this map.

Rows 25–29 carry cloud projection and sky fill. The vertex shader uses
the same world-space transmittance map as near terrain to attenuate
direct light while retaining sky and ambient light. A missing or disabled
map leaves the shadow response unchanged. Check for
`DH cloud shadows active, shared terrain transmittance`.

For DH 3.4.1 and 3.5.0, [DistantColumnsMixin](../src/main/java/com/metallum/mixin/render/DistantColumnsMixin.java)
copies the top of each column while the worker owns the main 64×64 render
source. Never retain a pooled source or read adjacent cropped sources as
full sections. [DistantTerrainHeights](../src/main/java/com/metallum/client/metal/render/DistantTerrainHeights.java)
keeps bounded 1, 2 and 4-block grids per client level. Each submit slot
has a 1024×1024 window at vertex buffer 29 (2 MiB per slot). Upload only
changed pages. Positions use the unwarped mesh origin and signed block
coordinates before wrapping the page address. Zero means unknown.
Bits 0–13 hold the top Y plus 8192, bit 14 marks leaves and bit 15 marks
water. The sun shader skips the water height when evaluating casters.

After the heights, buffer 29 stores 192 KiB of water data per slot.
Vertex row 30 X gives its offset in ushort elements, or zero when unavailable.
Each 64×64 page has 8×8 cells. A cell holds six ushorts for the encoded
surface height, water area, three area-weighted RGB sums and the area-weighted
thickness of the top water segment, capped at 28 blocks per column. One column
covers 1, 4 or 16 blocks depending on detail. Mixed-height cells are invalid.
Top water vertices sample the four adjacent cells at the unwarped world
position, so neighboring sections agree on the tint at a shared corner.
Missing samples, other elevations and land contribute no weight. The mesh
tint remains the fallback and fades back in near the window boundary.
The tint window stays available with shadows and reflections disabled.

For styles with shoreline optics, row 30 Y holds the luminance extinction
coefficient from the style's absorption, optical depth and scattering, and Z
holds transmission. Above water, estimate the path through a horizontal
surface from the interpolated thickness and view angle. Apply absorption to
the transmitted background and attenuate the body tint before adding sky
radiance. Missing thickness falls back to angle-based opacity. This is an
estimate because one merged quad can span several depths.

DH 3.5.0 normally replaces translucent vertex opacity with atlas alpha.
For its recognized transparent terrain shader pair, a flat flag at location 9
preserves the calculated opacity on those water tops. Atlas RGB, model
cutouts and other materials keep their usual texture processing. An occupied
location or unknown layout skips the pair adaptation. DH 3.4.1 uses the
vertex calculation directly.

During daylight, blend the last cascade into eight vertex samples along
the sun direction. A tree can shade the neighboring hillside and other
crowns, with partial transmission through leaves. Take the stronger of
this shadow and the existing skylight estimate. No extra shadow pass.
Check for `DH directional terrain shadows active` with a loaded surface.
Shadows are approximate on merged faces, overhangs and sparse data.
The ray reaches about 30 horizontal blocks. Its effect fades from 260 to
410 blocks from the camera and near zenith. More distant terrain retains
the skylight estimate. Missing heights, night and water use the previous
lighting path. This does not extend full-detail Minecraft cascades.

Advanced celestial lighting in air blends back to DH in caves and near
emitters. Water opacity responds to viewing angle, and absorption varies
from daylight to night before the biome tint. On enhanced water, rows 17
and 18 store linear sky and horizon radiance. Row 17 W includes the style
strength and roughness response. Row 18 W stores signed twilight strength.
The sign follows
the sun even when the moon takes over illumination. The tint builds with
distance and grazing angle toward sunrise or sunset and fades in bad weather.
Horizontal water can receive the sky gradient even with scene reflections
OFF. The vertex shader decodes the DH body color, applies the same water
Fresnel curve and open-sky response as the near surface, then encodes
the result for DH. Row 20 W controls how much of the body color the sky
displaces. The far mesh does not simulate near-field waves.
In SSR and Hybrid the scene composite can replace the
sky term with a visible object as described below.

In moonlight, row 20 Z carries the night weight scaled by the style's
water reflection strengths. The vertex shader attenuates the biome tint
and reduces transmission through distant water before adding the reflected
sky. Local light suppresses this adjustment. Both water paths use sky
irradiance when the night sky disc is black and ignore the sunrise fan's
RGB when its alpha is zero. Check the transition on a wide lake from above,
including at midnight and sunset.

The scene composite applies style mist to the linear DH color after
textures and occlusion. Rows 23 and 24 carry the extracted fog color,
inverse range and start distance. A zero inverse range disables this
step even when a reused slot still holds the previous color.

Without a current shadow map the shader uses a neutral depth binding.
Unknown mesh layouts or occupied slots skip the adapter.

## Reflected LODs on 26.4

On the classic transparency path with visible Hybrid receivers or glass,
[DistantWaterComposite](../src/main/java/com/metallum/client/metal/render/DistantWaterComposite.java)
asks DH to consume its pending composite on the still-open opaque pass.
Normally DH does this at the head of classic transparency, after MacLuma
has captured the reflection inputs. DH clears its own pending flag, so its
regular hook becomes a no-op. Do not draw the LOD mesh again or reuse a
previous frame. Check this ordering and the pending flag on DH upgrades.
No DH dependency is required. Underwater cloud ordering stays unchanged.

SSR and Hybrid use the same submission's DH depth and inverse transform where
Minecraft depth is clear. Convert the scaled DH inverse to the current
raster depth convention before building the reflection hierarchy. Use the
same conversion at exact intersections and for depth-aware filtering. Near
geometry retains priority. Read fogged DH radiance directly, including the
overlap where the composite replaces the fogged color. The combined depth
is private to reflection tracing. Refraction, motion and temporal depth
retain their own inputs.

[DistantFogFrame](../src/main/java/com/metallum/client/metal/render/DistantFogFrame.java)
borrows the coverage texture used by `fog_apply_to_dh`. Check submission,
resource lifetime and backing before sampling. Both direct and silhouette
hits fade as fog obscures their source. Distant water compares source
and receiver transmittance to avoid applying the first air segment twice.
Without compatible fog inputs keep the normal depth and distance tests.
The log reports `DH reflection fog coverage available` on first use.

When glass is visible, light shafts can be integrated before translucent
terrain. Preserve the missing fraction of this radiance on water and
restore the same submission's contribution when DH replaces the near
scene in the overlap. Test by toggling glass outside a fixed water crop.

When the receiver is water, test the DH depth texel center against the
receiver plane. The vertical footprint of half a texel bounds the independent
DH raster jitter. A coplanar sample within that uncertainty is a self-hit.
For both the main crossing and silhouette fallback, also require occupied
DH depth at the four axial neighbors. A jittered edge texel can still
report terrain depth where the resolved color already shows sky. This
discards the outermost texel of a DH silhouette, including isolated
one-pixel features. Full-detail water hits gather from Minecraft depth
alone so thin blades retain their own color and coverage.

### Distant water receivers

The [fragment adapter](../src/main/java/com/metallum/client/metal/render/DistantWaterShader.java)
traces water reflections in the current DH depth and color textures. The
separate overlap fade uses the same lookup for its LOD input. Bind the camera
relative to the 1024² window in X/Z and its world Y at fragment slot 30, and
the existing column buffer at 29. Keep water pages available at night.

The spare `zw` lanes of the second water vector carry DH's terrain jitter
for the current submission. Its source is the final read of `frameIndexMod8`
in the DH 3.4.1 terrain renderer. On DH upgrades, check the field read and
the eight offsets in `terrain/blaze/vert.vsh`. Missing, stale and disabled
phases use zero. Reconstruct the height on the shifted depth ray and intersect
that plane at the pixel center. Search the shifted depth raster, then sample
the resolved color at the continuous crossing in unshifted coordinates.

Require the depth-reconstructed receiver to match the top of a water column
within 0.32 blocks. Start at that receiver and project the reflected direction
into DH screen space. Sample up to eight depths to bracket a hit, then refine
within twelve total depth reads. Test source height at the depth texel center
against the receiver's height to reject water self-intersections. Mix the
linear color of a hit above the receiver with grazing-angle Fresnel and the
416–480 block fade. Coverage, the combined Minecraft color, cloud depth and
LOD-only debug output keep their own paths.

Unknown or covered columns and rays leaving the screen keep the original
water shading. Very thin objects and coarse shoreline cells can still leave
small gaps. Check the composite and fade adapters after DH or SPIRV-Cross
upgrades. Verify a wooded coast and an inland pool above or below sea level,
then repeat with Hybrid off and without DH.

## Regression checks

The GPU tests in `hybridWaterSsrValidation` cover depth conventions,
occlusion and fog for the full-detail receiver. Check the distant water
separately with the actual DH mod.

Run `./compile.command check` for the release port. The shader and runtime
tests cover the optional path without bundling DH. With the actual DH JAR,
test a copy of a world in daylight, at dusk and at night. Turn across water
and the chunk boundary, change the view distance and reload resources.
Check that the log reports `Distant Horizons terrain lighting active`
with Advanced enabled, `DH sun receiver active` when a sun map is available,
and `DH water sky reflection active` only with sky reflection enabled. Test
the same shoreline with reflections OFF. With `ditherDhFade` saved as true,
fly across the transition at Temporal 40% and check sand and shallow water
for a regular grid. Turn away from the setting sun, then check the opposite
direction at dawn. Check that METALLUM + ADVANCED + TEMPORAL returns after
reload. Compare an identical run without DH. F2 images are SDR previews.
Measure actual display intervals with the [benchmark protocol](BENCHMARKING.md).
