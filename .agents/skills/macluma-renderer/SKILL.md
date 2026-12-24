---
name: macluma-renderer
description: Trace or refactor MacLuma Java, Metal and Swift rendering paths, including shader specialization, material parity, resource lifetime and native ABI.
---

Use [the map](../../../docs/README.md) and [extraction boundaries](../../../docs/AGENT_WORKFLOWS.md#refactoring).
Trace the failing draw from admission to its active shader. Check the selected
variant in the log. Generated GLSL, native terrain MSL and DH can implement
different parts of one effect. Test a meaningful control on each affected path.

- Material changes need vanilla and authored LabPBR cases. For reflections
  preserve explicit Off, FULL range and the shared geometry/SSR mechanism.
  Do not add a planar fallback.
- Use `scripts/agent.py native <part-of-symbol>` and the
  [native map](../../../docs/NATIVE_MAP.md) to locate an export and its owner.
  Run `scripts/agent.py test native backend` on affected targets.
- For ABI work record the offset, alignment, type, slot and owner before edits.
  Check Java packing, Swift FFM exports and shader declarations together.
  Check failure exits and frames in flight, including world/device replacement.
- For shader extraction preserve emitted text, specialization order, initialization
  order and fallback behavior. An unexpected golden mismatch is a diff to inspect.
  Do not refresh hashes merely to make a refactor pass.
- For a mechanical lighting refactor, save both same-target JARs and run
  `scripts/agent.py shader-diff BEFORE.jar AFTER.jar`. Check the
  [module map](../../../docs/AGENT_WORKFLOWS.md#refactoring) before moving a
  text block. Column-zero preprocessor lines affect Java indentation stripping.
- Use `scripts/agent.py test shaders backend --plan` to inspect focused tests.
  Check ports and the relevant client after unit tests. Keep behavior changes
  and mechanical extraction independently reviewable.
