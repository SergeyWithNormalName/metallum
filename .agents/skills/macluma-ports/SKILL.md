---
name: macluma-ports
description: Build, test or install MacLuma for Minecraft 26.2, 26.3 or 26.4, diagnose RenderPearl patch drift and distinguish staged builds from live JARs.
---

Read [the build contract](../../../README.md#build) and [local checks](../../../docs/AGENT_WORKFLOWS.md).
Resolve the requested target before editing. Plain Gradle means 26.2. The 26.4 port
is the result of applying 26.3 and then 26.4 to the current tree.

- Run `scripts/agent.py doctor` and `scripts/agent.py ports`. On patch failure,
  locate the base hunk and inspect the intermediate 26.3 source under a fresh
  temporary directory inside build/. Check for changes in semantics, including
  camera offsets, bindings and Sodium layouts. Never regenerate a patch from a
  working tree containing unrelated changes. Rerun both overlay and compile checks.
- Preview `scripts/agent.py test shaders --target 26.4 --plan`. Select suites
  for the touched paths. Use `--no-install` when testing candidates. The normal
  compile.command installs automatically even when extra test tasks are passed.
- Run `scripts/agent.py profile --jar <tested-26.4.jar>` before and after
  installation. The check reads Fabric mod IDs and compares SHA-256 even if
  filenames differ. Restart after an update before verifying a live run.
- On an installation request check for a running client and preserve the previous
  artifact. Match the tested build to the installed bytes. Report the target,
  test scope, installation and any actual gameplay checks separately.
