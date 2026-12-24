---
name: macluma-visual-qa
description: Reproduce MacLuma rendering bugs on a disposable Minecraft client, compare images across builds and distinguish runtime evidence from shader tests.
---

Read [visual runs](../../../docs/AGENT_WORKFLOWS.md#iron-room). For a lighting
loss on metallic blocks, use the room probe. Keep the original baseline and
the candidate. Compare both roof states with and without a torch. A stable
picture can still be wrong if the light never contributes. Inspect restored
versus closed and watch for changed overall material brightness.

Require `ROOM_FULLSCREEN` and matching display dimensions in both cases.
A fullscreen preference in the copied settings alone cannot verify the SDL mode.

For an opening in a wall, match the saved pose, torch placement and time of
day. Use the [saved room mode](../../../docs/AGENT_WORKFLOWS.md#saved-room)
and check both early and settled frames. Verify the live JAR with
`scripts/agent.py profile --jar <tested-26.4.jar>` before changing code.

For other scenes choose the relevant controls. For example, hold time, pose,
weather and style fixed across DH transitions. For water include a real
sunset and midnight with zero horizon alpha. For cave lighting check terrain,
entities and the hand. For motion capture consecutive frames with the same
route and scaler history. A screenshot alone cannot validate stability.

Use a private snapshot and disposable profile. Keep HUD, FOV, pack list and
frame generation comparable. Record actual renderer, settings, JAR digest,
output size, dynamic scale and any forced switches. Keep diagnostic mods
outside production builds and never copy them to the live profile.
For FPS evidence use metallum-benchmarking separately.
