# Shadows

## Solar cascades

`SunShadowLayout` defines the cascade budget and `SunShadowStabilizer`
stabilizes camera-relative texels. Reset stabilization on discontinuities such
as a world change or teleport. The current distance, map resolution and filter
policy come from the layout and active lighting preset.

Camera translation advances in pairs of texels on both light-space axes to
preserve the thin caster pattern. A fixed 22.5° roll around the light axis
spreads parallel edge crossings across samples as the sun moves. The cache
accounts for the snapped centre in its XY bounds.
The receiver sphere reserves the configured
sprint FOV, including the FOV effects slider. This trades some standing
resolution for a fixed lattice during acceleration and braking. Wider views
and strong zooms use their own projections. The static cache compares unit
light directions by chord length. Its tolerance decreases with squared
solar height toward the horizon because a small rotation moves a long
shadow much farther there. Translation, invalidation and age guards still apply.

In the native solid pass, vertical faces receive lateral skylight even when
direct sunlight is blocked. With GI off, a bounded ground bounce term uses
horizontal incident sunlight. Both terms require local sky access and scale
with ambient occlusion. Cutout leaves retain their existing SSS response.

| Preset | Cascades | Resolution per cascade | Maximum reach | Slice overlap | Final fade |
| --- | ---: | ---: | ---: | ---: | ---: |
| Low | 2 | 768 | 80 blocks | 40% | 42% |
| Medium | 3 | 1024 | 160 blocks | 17% | 28% |
| High | 3 | 1280 | 192 blocks | 9% | 9% |
| Ultra | 3 | 1536 | 192 blocks | 9% | 9% |

The camera far plane can shorten reach. The receiver blends adjacent visibility
in the overlap and fades the final cascade toward unshadowed light. The caster
and receiver must agree on reverse depth. Cloud transmittance multiplies direct
celestial visibility. See [Cloud shadows](CLOUD_SHADOWS.md).

Low places the first split at about 23.7 blocks of view depth with a
0.05-block near plane. Both maps contribute from about 14.2 to 23.7 blocks.
Cutout plants share this transition with solid terrain. The wider overlap
can cost an extra comparison in that band. Map count and size stay fixed.

Check receiver bias in world units. A constant normalized depth offset
scales with the orthographic depth range, including caster extrusion.
Too large an offset on the second map breaks up shadows along one-block
steps and erases grass shadows before the transition. Check a terraced
sand bank and approach a meadow with a low sun as well as at noon.

With [Thin Material SSS](LABPBR.md) active, the native cutout caster reads
the existing specular atlas at fragment slot 4. Alpha holes remain open.
For blue codes 128–255, one light-space texel per 2×2 group skips the thin
surface. A trunk or wall can still write its depth there. Solid casters
do not bind the atlas. All layers use the same phase, so fully covered
foliage transmits about a quarter of direct light regardless of layer count.
Holes, sky light and solid geometry still change the result. This estimates
coverage, not optical thickness.

Native terrain integrates a sliding 2×2 footprint on Performance and
a separable tent on higher presets. Both use four bilinear comparisons.
For fractional texel phase f the tent weights along each axis are
`[1-f, 2-f, 1+f, f] / 4`. Each parity sums to one half. Adjacent pairs
share a single bilinear sample, preserving the quarter transmission
of a closed canopy. Narrow shadow edges are slightly sharper than under
the previous box filter.
There are no additional maps, draws, or frame-dependent noise. Keep the
filter aligned with the caster. Sampling just one comparison exposed a
regular pattern, and inferring foliage from four comparison results produced
serrated edges. Check the canopy probe in `terrainVertexValidation` and
inspect both a trunk under a canopy and an iron grate while moving.

One accepted mesh can feed several L5 uploads. `VoxelUploadBatch.terrainRevision`
tracks edits, accepted meshes and unloads in Java. After refreshing the
static cascades, `SunShadowCache` can ignore further uploads with the same
world, clipmap generation and terrain revision. Pure scrolls reuse the
revision. Unknown or saturated revisions keep the per-batch check.
The camera footprint, light direction, cache age and explicit invalidation
still control reuse. Check `shadowValueValidation` and `voxelOccupancyUnitTest`
when changing this handoff.

## Local voxel shadows

L5 publishes world occupancy clipmaps. L6 maintains bounded pages for local
light visibility, with static residency and separately admitted moving sources
and proxies. `LocalVoxelShadowLayout` and `LocalVoxelShadowAtlasLayout` define
the limits. Preserve the associated world, source identity and lighting
generation when publishing descriptors. An acknowledged resident page remains
readable until its last GPU submission completes.

The dynamic L6 kernel reads a table of shape definitions and up to three
volumes of per-block shape IDs. Each input has its own pool of three versions.
A dispatch pins all four inputs until its command buffer completes. Sparse
uploads keep unchanged versions, which may have multiple outstanding readers.
The CPU only writes idle storage. A failed reservation leaves the published
set unchanged. Run `dynamicVoxelShadowValidation` for the delayed-submission
and sparse-update cases.

Static foreground replacement can prepare a CPU page before retiring a
capacity victim. Completion and upload recheck eligibility. A queued or
building page cannot replace source authority until it can be published.
Use residency and fallback telemetry to diagnose missing coverage.

Static CPU pages from the exact 4× L5 level refine cubemap rays through a
proven opaque block edge. The emitter must be one centred block. Only the two
texel diagonals on each face are checked. When one side of a two-plane
crossing is solid and the other side and through-path are clear, the page
stores half RGB transmittance at that distance. A later full opaque hit keeps
its original distance and zero transmittance. Partial shapes, transparent
materials, ambiguous crossings and coarse L5 pages keep their original trace.
The same four-tap filter reads these hits using the existing layer format.

Inside a single cubemap face, opaque raster and half-diffuse capture first
test the four nearest-hit records together. Each tap must prove visibility
by depth or the receiver plane, or prove complete occlusion. Partial
transmission in front of the receiver, invalid data and face seams follow
the layered filter. `validateInteriorShadowFilter` in `terrainVertexValidation`
compares the two paths on all six faces. Crossed plants have a zero plane
normal and still require per-light depth tests even in very bright rooms.
For these receivers the layered filter can use radial depth directly,
including at cube seams. It retains the same four taps, weights and
cumulative RGB transmittance. Never opt a nonzero receiver normal into
that path.

For an uncached descriptor (`0`), native opaque and cutout terrain gates
approximate block-source diffuse light by the receiver's vanilla block light.
The weight rises smoothly from zero to full over the first light level. This
also bounds the fallback outside page coverage. A positive value can come
from a different source, so this is only a rejection test for unlit cells.
Moving sources remain independent of the lightmap. Ready (`1`) and stale-retained
(`2`) sample their resident page. Building (`3`), failed (`4`) and unknown
states suppress direct contribution when the local-shadow contract is active.
Local specular requires a ready or stale-retained page and applies its own
material and receiver guards. Keep receiver-plane correction separate from
the bounded local self-hit allowance.

The Advanced `core/entity` shader covers mobs and first-person hands.
It carries the first block-light level in the unused alpha lane of the direct
lighting tint. Vanilla texture alpha and overlays are separate. Only a block
emitter (prepared metadata bit 4) with a zero shadow reference uses that mask,
including when the optional shadow packet is unavailable. A held torch can
light a mob even when its vanilla block light is zero. For a regression check,
compare the same stationary mobs and empty hand over buried lava and after
removing it from a disposable world. Then check a placed and a held torch.

Native opaque and cutout terrain also samples resident pages for axis-aligned
faces within a block. The receiver-plane test handles coincident hits on
structural faces such as fence posts and slabs. Dry rails receive shadows but
their block-wide selection boxes are omitted from L5 occupancy. Waterlogged
rails still publish their fluid.
