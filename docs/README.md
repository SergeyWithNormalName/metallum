# MacLuma developer documentation

Start with [build targets and installation](../README.md#build) and
[project rules](../AGENTS.md). Plain Gradle uses the 26.2 source tree.
The default packaging command builds the 26.4 release port. Check the selected
version before investigating a bug.

| Task | Read first |
| --- | --- |
| Start a review, select tests or reproduce a lighting issue | [Agent workflows](AGENT_WORKFLOWS.md) |
| Find a Swift export, its Java binding or the owner of a GPU operation | [Native code map](NATIVE_MAP.md) |
| Follow a frame from Minecraft to Metal | [Architecture](architecture.md) · [Metal backend](metal-renderer.md) · [Resource lifetime](memory.md) |
| Change shader inputs or materials | [Terrain ABI](terrain-shader-abi.md) · [LabPBR](LABPBR.md) · [HDR](HDR.md) · [Visual styles](VISUAL_STYLES.md) |
| Render distant terrain on Metal | [Distant Horizons](DISTANT_HORIZONS.md) |
| Trace light or shadow errors | [Lighting](lighting.md) · [Shadows](shadows.md) · [Cloud shadows](CLOUD_SHADOWS.md) · [Global illumination](GI.md) |
| Work on atmospheric or water effects | [God rays](GOD_RAYS.md) · [Local sources](GOD_RAYS_LOCAL_SOURCES.md) · [Caustics](WATER_CAUSTICS.md) · [Reflections](REFLECTIONS_RANGE.md) |
| Debug scaling, interpolation or display cadence | [Temporal and DRS](TEMPORAL_UPSCALING_DRS.md) · [Frame scheduler](promotion-frame-scheduler.md) |
| Investigate performance | [Profiling](performance.md) · [Measurement protocol](BENCHMARKING.md) · [Decision log](../OptimizationHistory.md) |
| Evaluate an old experiment | [Baseline decisions](BASELINE.md) · [Open engineering risks](../TECH_DEBT.md) |

## What belongs here

Keep one page per active contract. Update it with the code and use relative
links. Record unresolved risks and a way to check them in the debt register.
Record measured outcomes, rollbacks and conditions for retry in the decision
log. Date evidence and name the tested version. Keep raw captures, generated
projects, old patch sets and task transcripts outside this guide.

Some GI documents are inputs to automated checks. The [GI guide](GI.md)
distinguishes them from current runtime instructions. Historical commands in
measurement reports apply only to their original revision.

After staging documentation changes, run `python3 tools/check_doc_links.py`
to catch missing or untracked file targets. The check covers inline relative
links. Review section anchors and external URLs separately.
