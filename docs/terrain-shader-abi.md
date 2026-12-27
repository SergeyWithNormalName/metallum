# Native terrain shader ABI

The Sodium and vanilla vertex entry points produce a shared
`TerrainVertexOut` for the native lighting and water fragments. The checked-in
source targets Minecraft 26.2. The build applies version overlays for 26.3
and 26.4. See the [build instructions](../README.md).

## Sodium vertex input

| Attribute | Offset in buffer | Metal format | Meaning |
| --- | ---: | --- | --- |
| 0 | 0 | UInt2 | High and low position words. The lower 30 bits of each word contain three groups of ten bits. The upper bits carry Metallum's surface information. |
| 1 | 8 | UChar4Normalized | Tint RGBA |
| 2 | 12 | UShort2 | The low 15 bits of each coordinate specify atlas UV. Bit 15 selects the direction of the UV shrink. |
| 3 | 16 | UChar4 | Block light, sky light, material, region-relative section ID |

The stride is 20 bytes for the compact Sodium layout on these targets. The Metal vertex descriptor supplies the mesh buffer index. Packed integers and positions are decoded before applying the view and projection matrices. Atlas coordinates, positions, and fog distance use FP32.

## Vertex packet and resource slots

| Slot | Stage resource | Size or type |
| --- | --- | --- |
| Buffer 0 | Sodium globals | 192 bytes |
| Buffer 4 | Draw constants | 20 bytes |
| Texture and sampler 2 | Lightmap | Texture2D |
| Texture 3 | Section fade times | R32_SINT texture buffer |
| Buffer 21 | Optional packed vertex light | One UInt16 per vertex |
| Buffer 22 | Optional vertex light control | UInt32 |
| Buffer 23 | Plant wind, cutout color and shadow passes | One float4 per submission |

Wind stores the camera XZ position modulo 256 blocks, a 64-second cycle
in turns and the weather-adjusted strength. Integer frequencies keep
the phase continuous as the camera or clock wraps. Crossed flowers (7),
upper halves (8) and grasses (15) share the four-bit position carrier.
Sodium uses the V shrink sign to identify plant tips. Vanilla uses
the section-relative vertex height (bit 24 on plant records) or the
baked corner height on 26.4. The vertex output uses bit 4 for the
Temporal reactive mask. The mesh format remains unchanged.

The globals packet follows std140 offsets. Projection and model view start at 0 and 64. Fog color, environment fog and render fog start at 128, 144 and 152. Atlas texel size and UV shrink start at 160 and 168. Fade rate and the RGSS flag start at 176 and 180. The draw packet stores its three FP32 translation components at 0, 4 and 8, followed by signed time at 12 and unsigned region ID at 16. Fade table indices are `regionId * 256 + drawId`. The Metal headers assert the struct sizes and offsets at compile time.

## Minecraft 26.2/26.3 vertex input

`terrain_vertex_vanilla` consumes the 28-byte `DefaultVertexFormat.BLOCK` layout
used by the 26.2 and 26.3 vanilla routes.

| Attribute | Byte offset | Metal format | Meaning |
| --- | ---: | --- | --- |
| 0 | 0 | Float3 | Section-relative position |
| 1 | 12 | UChar4Normalized | Tint RGBA |
| 2 | 16 | Float2 | Atlas UV |
| 3 | 24 | Short2 | Packed block and sky light and Metallum material tags |

The two original light coordinates retain the low byte of each UInt16. The high byte of the first word carries the material tag. The high nibble of the second word carries the GI face and axis-aligned flag. The low nibble of that byte carries the low four bits of submerged depth. Material codes matching `tag & 0xcf == 0x8f` identify a depth tag and carry the two remaining depth bits at positions 4 and 5. The decoder reconstructs the shared 1–63 block caustic depth. Other material codes match the fragment contract shared with Sodium.

RenderPearl can move the section coordinates and fade into a 16-byte per-instance stream. Its attributes 4 and 5 are Int3 section origin at offset 0 and Float visibility at offset 12. Metal specializes the uniform and instance paths separately.

| Slot | Resource | 26.2 | 26.3 |
| --- | --- | --- | --- |
| Buffer 5 | Globals | Camera block at byte 0, fractional offset at 16, RGSS at 52 | Same camera prefix, RGSS at 44, actual binding length 48 bytes |
| Buffer 6 | Projection | Float4x4 | Float4x4 |
| Buffer 8 | Terrain | — | Model view at byte 0 and UInt2 atlas size at 64 |
| Buffer 9 | Fog | Float4 color followed by Float2 environment and render distances | Same prefix |
| Buffer 10 | ChunkSection | Model view at byte 0, visibility at 64, UInt2 atlas size at 72, Int3 origin at 80 | Int3 origin at byte 0 and visibility at 12. The instance path omits this binding. |
| Texture and sampler 1 | Block atlas | Texture2D | Texture2D |
| Texture and sampler 2 | Lightmap | Texture2D | Texture2D |

`terrainVertexValidation` checks the vertex and uniform contracts. The
Metal header asserts the uniform prefix offsets.

## Minecraft 26.4 terrain overlay

The [26.4 overlay](../gradle/minecraft-26.4.patch) adds
`terrain_vertex_vanilla_packed` and its matching shadow caster. The vanilla
packed vertex texture is bound at texture 3. Single-draw uses the section packet
for position, visibility and the face and baked-vertex buffer starts. Multidraw
uses attributes 0–2 for those fields. The decoder reads light and material
carrier per face and the baked vertex position and UV per corner. Both color
and shadow use the same decoder.

The Sodium globals grow to 208 bytes with a camera-relative offset at 144.
Environment fog starts at 160, render fog at 168, atlas texel size at 176,
UV shrink at 184, fade rate at 192, and RGSS at 196. The draw packet remains 20
bytes. The port registers
`mc264TerrainSemanticUnitTest` for the packed material carrier.

## Baseline specialization

| Function constant index | Type | Purpose |
| --- | --- | --- |
| 0 | UInt32 | Feature flags. Bit 0 admits separate vertex light buffers. Bit 1 exports the raw block-light receiver. Bit 2 enables G6 Dynamic GI. Bit 19 selects the Minecraft layout, bit 20 selects the RenderPearl uniform contract and bit 21 uses per-instance section data. |
| 1 | UInt32 | Pass. 0 selects SOLID, 1 selects CUTOUT and 2 selects TRANSLUCENT. |
| 2 | UInt32 | Reflection mode. 0 selects OFF and 3 selects Hybrid in the translucent pass. |

Metal only receives the constants declared by the entry point. Native terrain uses
the packaged metallib first. If it fails to load or lacks a requested entry,
Metal compiles the same terrain sources on demand and caches each library per
device. The build expands
local headers separately for each translation unit to preserve its feature
macros. The fallback covers raster, shadows, water Hi-Z, tile lighting and the
sparse compute evaluator. Run `./gradlew forcedSourceStartupValidation` to
exercise source extraction and function specialization without the metallib.
Run `./gradlew partialLibraryStartupValidation` to check a valid base library
that lacks terrain functions. Both tests leave the packaged library intact.

The persistent PSO archive key incorporates the JAR and metallib hashes, the
authored LabPBR specialization, macOS version/build, architecture, GPU model
and registry ID. No archive is opened if the JAR has no metallib.

### Advanced terrain preflight

Resource reload verifies the ordinary SOLID, CUTOUT and TRANSLUCENT pipelines for the installed terrain backend before publishing the standard Native MSL Advanced generation. It prewarms the configured scene color format with D32 depth, the R8/D32 sun-shadow casters, and the actual HalfDiffuse and water Hi-Z utility attachments. Entity and End Portal shaders retain their GLSL source checks. Terrain GLSL remains available for explicit comparison, older render contracts, and experimental layouts outside the native ABI.

## Dynamic GI vertex bindings

Feature bit 2 enables the G6 receiver. Buffer 16 points to the first 96 bytes of the camera packet. Buffer 25 points to the 208-byte GI receiver packet. Buffers 28 and 29 carry the near/far topology. Textures 6–9 carry the packed RGB SH channels and support. Vertex specialization selects these resources together. The interpolated GI value carries support-premultiplied radiance and the support in its alpha channel.

## Opaque raster

The Advanced SOLID and CUTOUT color passes specialize the backend’s packaged vertex function and `terrain_fragment_opaque` by default. Metal binds the vertex stream at the first free vertex buffer slot supplied by the descriptor. The shader uses the existing L3/L6 world-space light and shadow buffers directly.

| Bit in function constant 0 | Specialization |
| ---: | --- |
| 3 | Ambient-only terrain |
| 5 | HalfDiffuse field |
| 6 | Sparse SOLID gather or CUTOUT mask |
| 7 | Authored LabPBR maps |
| 8 | Thin SSS |
| 10 | Reactive output |
| 11 | Zero-sky lighting |
| 12 | HalfDiffuse capture |
| 13 | Two sun cascades |
| 14 | Single depth compare |
| 15 | Hybrid conductor body attenuation |

The opaque entry writes scene color at 0 and optionally an R8 reactive value at 1. Sparse SOLID adds RGBA32F at 2–4 and RG32F at 5. Sparse CUTOUT writes only the erasure marker at 2. HalfDiffuse capture replaces scene color with its RGBA32F packet and removes the reactive output. The Metal validation test exercises the pipeline vertex descriptor, resource pruning, and these attachment formats.

## Translucent raster

The standard straight-alpha TRANSLUCENT pass uses the native terrain path in Off and all three shared reflection configurations. The ordinary variant emits source and transmission at color 0, indices 0 and 1. The reactive variant reads and writes the destination at raster order group 0, blends in that group and emits a float at color 1. Both use the same shaded source and transmission.

Both variants read destination color in raster order group 0 for waterfall refraction.
The opaque snapshot omits intervening translucent surfaces. When its center color
including light shafts differs from the destination, the waterfall transfers
the refracted sample's share back to the live background. Horizontal water
and underwater interfaces retain their own transmission rules.

| Bit in function constant 0 | Specialization |
| ---: | --- |
| 3 | Ambient-only translucent variant uses the analytic environment and exact local L6 lighting. Cloud capture and Hybrid water hits are absent. Glass keeps its scene inputs. |
| 11 | Zero-sky translucent variant omits direct celestial terms and cloud/sun shadow arguments. |
| 16 | Water star reflection. Texture and sampler 8 exist only when `metallum.waterReflection.stars` is enabled. |
| 17 | `metallum.geometryReflection.waterTextureWarp` enables warped atlas color while retaining the motion carrier for scene refraction. |
| 18 | `metallum.geometryReflection.waterRefraction` enables above-water scene transmission. The analytic underwater interface and glass are independent. |

The fragment consumes scene color and depth at textures 6 and 7, reduced
receivers and reflection colors at 9 and 11, cloud capture at 23, the glass
depth pyramid at 25 and light shafts at 26. Textures 23 and 26 share the
cloud capture specialization. A width-one texture at 26 disables shaft
restoration. Otherwise RGB holds integrated radiance and A holds the length
of the view ray. Glass retains its scene inputs when water refraction is
disabled. Geometry-only binds a width-one pyramid to disable glass and ice
screen fallback. Hi-Z receiver capture uses a separate entry with an RGBA32F packet
for octahedral normal, linear depth and packed receiver kind and roughness.
Reflection and water evaluation use FP32 view position and wave coordinates.

The 256-byte `ReflectionView` packet carries a signed world-ray limit in
`viewUp.w` at byte 140. Positive selects Hybrid, negative selects Geometry
and zero selects SSR without world pages. The native entry
`metallum_reflection_hiz_encode_v7` takes a final texture pointer for DH
fog coverage (screen trace texture 8). Supply the width-one sentinel
without current DH data. Geometry-only skips the screen trace entirely.

## Hybrid terrain pages without Sodium

The stock section compiler remains the source of geometry. The vanilla adapter reads the completed SOLID and CUTOUT BLOCK quad streams while the section task owns the buffers, uses the stock quad index order, and submits the canonical reflection triangles with the original UVs, tint, and light coordinates. The reflection payload uses the existing two-triangle layout and the shared alpha cutoff, page memory, and ownership contracts. Translucent terrain stays in the receiver pass.

The render thread accepts a page with the corresponding section upload. Section edits, retirement, column changes, world changes, and atlas reloads invalidate their source receipts. The water pass latches terrain and chest pages together. The bounded preloader reuses Minecraft's worker and only schedules an existing section owner with all neighboring columns loaded. It certifies air only from the loaded physical section or the world's vertical bounds.

## Sparse evaluator bindings

The sparse compute entry shares the existing queue and composition pass and uses the packaged Metal function on the standard Native MSL route. The properties `metallum.nativeTerrain.opaqueProbe`, `metallum.nativeTerrain.translucentProbe`, `metallum.nativeTerrain.shadowProbe`, and `metallum.nativeTerrain.sparseEvaluator` can be set to `false` for a GLSL control run.

| Buffer | Contents |
| --- | --- |
| 0 | 48-byte receivers, each with three Float4 values |
| 1 | Float4 diffuse results with the pixel index in the raw bits of alpha |
| 2 | Padded invocation count |
| 3 | Receiver permutation with `0xffffffff` for unused entries |
| 7 | Pretransformed light world positions and radii |
| 13–16 | L6 page references, hit data, entity proxies and frame parameters |
| 26 | 640-byte environment packet |
| 27–30 | 256-byte L3 parameters, 48-byte lights, 8-byte cluster headers and UInt16 light indices |

The raster attachment allocation remains 56 bytes per pixel. The evaluator consumes its 48-byte packed receiver representation after the CUTOUT erase and D32 check. Java uploads, the GPU cluster producer and both native stages reuse the existing layout.
