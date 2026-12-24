---
name: macluma-review
description: Audit MacLuma release readiness or verify another agent’s patch, identify its actual Git base and reproduce claims before integration.
---

Start with the [review checklist](../../../docs/AGENT_WORKFLOWS.md#review).
Treat reports and pasted transcripts as claims to verify. For a read-only
audit respect the requested boundaries, including local build and profile writes.

1. Locate the actual revision and check for uncommitted edits in the relevant
   checkout. Check ancestry and inspect the current code for later reversions.
   A commit already reachable on main usually needs verification only.
   For a reported regression, match the installed bytes with the tested
   artifact using `scripts/agent.py profile --jar <tested-26.4.jar>`. Check
   the launch timestamp and profile log before drawing conclusions.
2. Compare each changed behavior with the parent under matched conditions.
   Review changes to tests, assertions, fixtures and goldens as carefully as
   production code. Include an unaffected case and an inverse control.
3. For a fix or merge request keep unrelated work intact. Never import an
   entire experimental branch by default. If the patch is already present,
   do not replay it. Recheck the integrated state, target and installed bytes.
4. Report findings by severity with paths, trigger, evidence and remaining
   uncertainty. A clean build, launch, in-world capture and measured performance
   are four distinct results. Publication is a separate action.
