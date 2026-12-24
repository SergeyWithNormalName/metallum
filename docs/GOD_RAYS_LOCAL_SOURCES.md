# Local God Rays

The Graphics God Rays selector can request local scattering alongside Sun and
Moon. Ultra requests both by default through the preset. The persisted local
preference lives in `metallum-local-god-rays.properties`. Admission requires
Advanced Lighting, the Metallum material contract, a supported scaler path,
FP16 scene color and matching L5 voxel occupancy. A saved Off disables the local
pass.

## Static-source authority

`GodRayLocalStaticSourceSelection` queries the existing
`AdvancedLightRegistry`. The table works with Global Illumination Off and is
built independently of GI injection. It uses the `GiDirectSourceLayout`
three-cascade brick topology with 16 prioritized sources per brick. Exact
sphere/AABB intersection and canonical registry priority bound the selection.
A rebuild uses grouped XY-plane queries. The table stays cached while the world
token, static-light epoch and snapped brick origins match. Identity is checked
again after collection.

The MSL integrator splits each view ray at brick boundaries and merges candidates
from the three cascades. Equal stable IDs and generations are sampled once.
Conflicting generations invalidate the source set. A segment can visit up to
48 candidates before the local 8-block radius clamp and sphere intersection.
L5 occupancy and optical data determine source-to-sample visibility.

## Composition and checks

The late composite checks frame and submission ownership and uses the captured
world depth with current depth to preserve first-person occlusion. Temporal
mode requires matching motion and reactive inputs, and the local pass updates
reactive coverage for its composite.

Check local scattering in open and occluded fixtures with GI Off. Include
insertion and removal, camera motion across brick origins and Temporal history
when changing source or composition logic. See [Celestial God Rays](GOD_RAYS.md).
