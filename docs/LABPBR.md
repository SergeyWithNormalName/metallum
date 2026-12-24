# LabPBR materials

Metallum reads LabPBR 1.3 maps for block terrain when Advanced materials are
admitted. The native opaque and translucent shaders share material decoding
and apply it in their respective shading paths.

## Material inputs

| Map channel | Use in Metallum |
| --- | --- |
| `_n` R/G | Tangent normal XY, reconstructed Z; UV-derived frame follows rotated and mirrored textures. Geometric normals remain authoritative for rain exposure and shadow offsets. |
| `_n` B | Material AO on ambient/sky diffuse, incoming GI and indirect environment reflection. Direct sunlight, local direct light and emitted radiance are not multiplied by material AO. |
| `_n` A | Height is currently unused. The internal companion atlas repacks this channel as a per-sprite presence marker; source pack files are never modified. |
| `_s` R | Perceptual smoothness. Metallum passes `1-smoothness` to its existing GGX implementation, which squares it internally to obtain LabPBR's linear roughness. |
| `_s` G 0–229 | Linear dielectric F0 (`code/255`). |
| `_s` G 230–237 | Predefined metal RGB F0 derived from the standard N/K table, using the existing Schlick Fresnel approximation. |
| `_s` G 238–255 | Generic metal using albedo as F0. Reserved IDs are not interpreted as dielectric reflectance. |
| `_s` B 0–64 | Porosity modulates the existing rain film, wet darkening and wet specular response. |
| `_s` B 65–255 | LabPBR SSS code. When Thin Material SSS is active, code 65 maps to zero and code 255 maps to a base back-scatter weight of 0.60. The user multiplier spans 0–4 and the style multiplier 0–1.25. The combined weight is capped at 3.0. |
| `_s` A | Surface emission, 0–254; 255 is the no-emission sentinel. Emission uses the existing bounded scene-linear HDR radiance scale and is composed as a radiance floor. |

Map roughness/F0 and mapped receiver normals feed current material highlights,
analytic environment and applicable Geometry reflections. Geometry's existing
single-bounce terrain source shading also samples normal, AO and emission maps.
Chest/entity source UVs use a separate atlas and retain their existing path.

## Fallback and priority

Missing or rejected maps retain `SurfaceMaterialPolicy` block classification and
the existing constants. Normal-only and specular-only maps work independently.
Water/glass preserve their specialized transparency and water style policies;
valid material-map inputs override the available surface properties.

Graphics Quality cycles Backlit Foliage (SSS) between Off (Low), Sun Only (Medium)
and All Sources (High and Ultra). Sun Only preserves the directional
transmission and leaf shadow filter. Local lights still illuminate surfaces
but do not transmit through them. The mode takes effect after restart.
The strength and style multipliers are independent. Legacy disabled profiles
stay off. Legacy enabled profiles use Sun only on Medium and All elsewhere.
An explicit `mode=OFF|SUN|ALL` overrides the lighting preset.

Authored `_s` data has priority. When it
is absent, fallback candidates include vanilla leaves, short and tall grass,
fern and large fern, vines, sugar cane, pale hanging moss, hanging roots and
blocks in `metallum:thin_sss_default`.

The fallback index admits sprites proven exclusive to eligible blocks. It
enumerates known weighted and multipart variants. A model state outside that
enumeration loses its fallback, and an unknown non-target model disables
fallback for the generation if its sprite uses cannot be ruled out. Celestial
back-scatter uses the direct light's cascade and cloud visibility. Back-facing
local scattering requires a usable local shadow page. A shared fern sprite
can be excluded even when the fern block is eligible.

Grass, ferns and other crossed wind plants use the upward sky normal
on both halves, even with wind disabled. The sky response no longer
depends on which plane of the crossed model faces the camera.
Native terrain still uses the geometric plane for backlighting. Transmission falls to zero at
grazing incidence. Dark pigment and partial cover affect both sides of a
thin surface. The directional lobe toward the light saturates smoothly below
80% of the front diffuse response at equal incidence and visibility. This
limit applies to direct illumination before tone mapping. Sky, ambient,
local lights and emission are independent. Zero sky or a fully blocked
light yields no transmission.

For a regression check, freeze the sun and look at the same leaves from
opposite directions at equal distances. Check both sides of the shadow
cutoff. Compare leaf texels separately from gaps showing sky. The paired
Metal probe in `terrainVertexValidation` covers dark and light materials,
grazing angles and zero through maximum SSS strength.

A zero user or style multiplier disables both the receiver and the
[transmitting cutout caster](shadows.md#solar-cascades). The atlas stays
available for live preview. At the submit boundary MetalDevice switches
terrain pipelines and invalidates cached sun shadows. Both variants live
until a cache clear or shader reload. Positive strengths share one variant.

The local light loop computes the back-face scale once per receiver and
checks the shadow reference before testing entity proxies. Only READY
pages contribute transmission. HalfDiffuse stores front lighting only, so
thin receivers still need the exact local path. The cutout pass runs that
path independently of the solid HalfDiffuse pass.

Companion maps are found as `<base>_n.png` and `<base>_s.png` in the effective
resource stack. A sidecar from below a higher-priority base texture is ignored.
`assets/minecraft/optifine/texture.properties` may declare `format=lab-pbr/1.3`
or `format=lab-pbr`. Undeclared sidecars are interpreted as 1.3. Explicit other
formats/versions are ignored, including oldPBR.

Where a valid specular map contains authored emission (alpha 1–254), the mask
takes precedence over the existing whole-quad emission and `_e` overlay in the
active Advanced renderer. Otherwise existing emission remains available.
Minecraft block-light levels and light registries retain their own sources;
texture emission does not automatically create a new world or clustered light.

## Texture lifecycle

The two companions use the base atlas's exact sprite positions, padding and
mip count. `_n` and `_s` sidecars are excluded from ordinary albedo stitching,
so a smaller data map cannot reduce the whole albedo atlas's mip level. Common
normal/specular sampling retains the baseline per-atlas samplers and LOD
behavior. Native Thin SSS fetches specular blue at the footprint's
integer mip level for an authored atlas. With generated sprites alone,
`LabPbrMipmaps.neutralSpecularImages` fills every padded sprite with the
same value at every level. Both the receiver and the shadow caster
can read the smallest mip directly. Keep sprite alignment and the authored
atlas specialization in sync across passes. Invalid UVs fail closed. Data-aware mips preserve material-code ranges
and treat alpha 255 as zero emitted light rather than interpolating it as color.
They are built at resource reload; no material textures or arenas are allocated
inside terrain draws. Texture disposal follows the existing deferred Metal
resource-release path.

Maps with different resolutions are resized to the base sprite frame at reload
using nearest data samples. Compatible animation sheets follow base frame order
and timing; static maps can repeat over animated albedo. Map sheets without
their own animation metadata can inherit a proportional base sheet. Explicit
incompatible frame sequences are ignored. Encoded material values step between
animation frames: interpolation is disabled to avoid inventing metal IDs or
emission sentinel values.

Each draw checks the actual block texture identity. Stale/unrelated base views
receive a neutral 1×1 pair. When no compatible maps exist, only that small pair
is uploaded; per-sprite neutral images and full companion atlases are skipped.
Atlas reload replaces the published companions and immutable emission metadata
together on the render thread.

## Validation

The material atlas covers block terrain. Height is reserved and item/entity
atlas integration is outside the current material contract.

Use `labPbrUnitTest`, `labPbrShaderUnitTest` and `labPbrCodegenTest`
for material decoding, resource bindings and generated shader variants.
`tools/create_labpbr_validation_pack.py OUTPUT_DIRECTORY` builds a fixture
with normal-only maps, different resolutions, static companions for animated
albedo, and channel-coded material and emission data.

See the [LabPBR material standard](https://shaderlabs.org/wiki/LabPBR_Material_Standard)
and [implementation requirements](https://shaderlabs.org/wiki/LabPBR_Implementation_Requirements).
