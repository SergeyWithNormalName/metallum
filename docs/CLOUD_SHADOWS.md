# Cloud shadows

Advanced Lighting derives cloud transmittance from the active cloud texture,
cloud mode and world state. The caster pattern follows the visible cloud layer
through resource reload and time changes.

| Minecraft cloud mode | Shadow mode | Maximum attenuation |
| --- | --- | ---: |
| Off | No shadow | 0% |
| Fast | Flat coverage | 78% |
| Fancy | Volumetric coverage | 83% |

`CloudShadowSource` builds wrapped coverage on reload.
`CloudShadowPolicy` defines 12-block horizontal cells, a 4-block Fancy slab and
vanilla animation offsets (400 ticks per cell). For Fancy,
`CloudShadowGpuResources` preintegrates eight samples through the slab for the
current celestial direction. Receiver shading projects along the light
direction and samples the repeated transmittance texture. Receivers above the
layer get neutral visibility. At low light elevations, projection fades by
`smoothstep(0.04, 0.10, L.y)`.

Cloud transmittance multiplies direct celestial diffuse and specular and
combines with terrain cascade visibility. Local light and ambient terms
use their existing inputs. The [reflection path](REFLECTIONS_RANGE.md) can also
use a cloud capture, with its own visibility and filtering.

Use `cloudShadowUnitTest` for mode, projection and coverage contracts and
`cloudShadowLightingUnitTest` for integration with direct lighting.
