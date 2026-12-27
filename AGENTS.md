# MacLuma development guide

MacLuma is the product name. The packages, mod ID, renderer and system
properties still use Metallum. Work from the current `main` checkout. Inspect
`git status -sb` before editing and preserve work in progress. Use
[the documentation map](docs/README.md) for current contracts and
[technical debt](TECH_DEBT.md) for unresolved risks. Dated measurements and
old checkouts describe the revision they were taken from.

## Start here

Use [the short workflow guide](docs/AGENT_WORKFLOWS.md) and the relevant
[repository skill](.agents/skills/). If discovery is unavailable, read its
`SKILL.md` directly. Start with `scripts/agent.py doctor`. Preview focused
checks with `scripts/agent.py test shaders --target 26.4 --plan`. During
audits avoid changing the installed mod, settings or saves.

| Task | Skill |
| --- | --- |
| Review a fix, release or another checkout | macluma-review |
| Trace or refactor the renderer, shaders or ABI | macluma-renderer |
| Reproduce a visual bug or compare captures | macluma-visual-qa |
| Package, test port overlays or install | macluma-ports |
| Measure or claim performance | metallum-benchmarking |

## Build and verify

- The source tree and plain Gradle tasks target **Minecraft 26.2**, ARM64
  JDK 25. Use the pinned Sodium version for each target. Read
  [Build](README.md#build) before changing ports or packaging.
- Run `./gradlew check` on the configured development Mac. Some tasks need
  Metal, local game settings and a hash-verified fixture. Run focused tests
  while iterating. A successful package alone says nothing about test results.
- For normal development deliveries, always install the latest verified
  26.4 build in `26.4 Metal` unless the user requests otherwise. Keep
  intermediate candidates and audit runs isolated.
- `./compile.command` builds **Minecraft 26.4 release** with Sodium
  0.9.4+mc26.4 in isolation and installs in ElyPrismLauncher
  `26.4 Metal/minecraft/mods/`. For an independently verified release JAR
  use `bash scripts/install-26.4.sh <jar>`.
- `./compile.command --minecraft 26.2` archives previous root JARs under
  `run/build-backups/`, updates `HDRMetal.jar` and installs in the existing
  `26.2 Metal/.minecraft/mods/` profile. Use that profile for 26.2 testing.
  Use `--minecraft 26.3` for the older RenderPearl port. Check port patches after edits
  to Java, resources, Gradle or validation tools.
- For a player report, check the actual profile before assuming a regression.
  Run `scripts/agent.py profile --jar <tested-26.4.jar>` before and after
  installation. A filename or a version string can identify several builds.
- For performance work read [OptimizationHistory.md](OptimizationHistory.md)
  for the affected subsystem, [BENCHMARKING.md](docs/BENCHMARKING.md) and use
  the `metallum-benchmarking` skill. Serialize GPU runs. Keep captures, private
  worlds, measurements and temporary builds out of source control.

## Renderer invariants

1. [MetalBackend](src/main/java/com/metallum/client/metal/render/MetalBackend.java)
   owns backend setup. GPU allocation, command submission and presentation
   belong on the render thread. Sodium workers publish CPU data only.
2. [MetalNativeBridge](src/main/java/com/metallum/client/metal/render/bridge/MetalNativeBridge.java)
   uses Panama FFM. Keep field types, offsets, alignments and sizes identical
   across Java, [Swift](docs/NATIVE_MAP.md) and the affected
   [Metal shaders](src/main/metal/). Update ABI tests together. Validate raw
   handles and return typed errors. Do not introduce Swift force casts.
   Locate a binding with `scripts/agent.py native <part-of-symbol>`.
3. Defer GPU resource release through the device and
   [MetalDestructionQueue](src/main/java/com/metallum/client/metal/render/MetalDestructionQueue.java)
   until submitted work finishes. Reuse backing pools or packet rings.
   No per-frame arena/buffer allocation or synchronous GPU readback.
4. Preserve [FULL Geometry reflection coverage](docs/REFLECTIONS_RANGE.md)
   and persisted OFF. Never enable a simplifier, proxy or capture override
   as an implicit optimization. Consult [baseline decisions](docs/BASELINE.md)
   before reviving old shadow, GI, entity or reflection experiments.

5. Keep common reflections for water, ice and metal. No planar water path.
   Keep visual style independent of the quality preset and retain shadows
   on Low.

## Temporary storage

Before cloning a world or profile, starting a capture batch, or building several
variants, estimate their peak temporary size and run
`scripts/agent_scratch.py check --reserve-gib N`. Leave 25 GiB free on top of
the estimate. Reuse one source fixture and stage only one comparison variant at
a time. Run disposable jobs through `scripts/agent_scratch.py run --reserve-gib N -- ...`
and put only their generated workspace under `$AGENT_SCRATCH`. Keep required
receipts, logs and selected captures under an ignored evidence path outside it.
Wait for all child processes before ending the job.

Follow [the storage workflow](docs/AGENT_WORKFLOWS.md#temporary-storage) for
preserving failed runs, compiler caches and evidence. Existing test runs,
source fixtures, launcher profiles and recovery archives need separate review.

## Finishing work

Check the diff, run relevant tests, report what was actually verified and
commit the task changes when tests pass. Keep one active checkout. Temporary
port builds belong under `build/`. Keep unique experimental evidence and
record the decision before retiring a scratch checkout. Never clean the
shared `run/` directory wholesale.
