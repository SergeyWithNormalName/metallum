---
name: metallum-benchmarking
description: Plan, run or review MacLuma Metal benchmarks, interpret evidence and record performance decisions.
---

# Metallum benchmarking

Read [the decision log](../../../OptimizationHistory.md) for the subsystem
and [the benchmark protocol](../../../docs/BENCHMARKING.md) before working
on performance. Keep commands in the protocol. Check the current launcher
and analyzer with `--help` before using flags from an old report.

- Use the official launcher, one run per host at a time. It uses a real
  fullscreen client, private local settings and read-only APFS fixtures.
- Verify exclusive fullscreen and the target framebuffer in `WINDOW_READY`
  before timing. Use the [display check](../../../docs/BENCHMARKING.md#fullscreen)
  to isolate startup issues.
- Separate A (preflight), B (diagnostic) and C (production acceptance).
  Frame counts must be positive multiples of 300. Short or detailed runs
  cannot establish production FPS.
- For C use 1800 warmup and 3000 measured frames, two or more independent
  runs per arm, matching conditions, no captures or diagnostic layers,
  valid local receipts and multi-run comparison. Reject thermal invalidity,
  unintended fallback, workload drift and incomplete teardown.
- Check visual parity, pacing, lows, GPU and CPU together. Label the evidence
  PROVEN, SUPPORTED, SPECULATIVE or UNKNOWN as defined in the protocol.
  Do not promote unaccepted performance candidates, disguise quality changes
  as optimizations or repeat rejected work without new evidence.
- Record the decision in the log. Remove rejected production code and verify
  the rollback. Keep raw measurements and worlds outside tracked sources.

Use `scripts/agent.py preflight` for the documented default 26.2 route.
If settings mismatch, `scripts/agent.py fixture` tests the tracked profile on
copies. Report a failed current preflight even if the copied profile passes.
For other routes retain the official launcher's explicit arguments. The
26.4 iron-room probe verifies images only. Runner changes touch
`MetalFxBenchmarkController`, `BenchmarkDisplay`, `BenchmarkEnvironment` and
`FrameInterpolationAcceptance`. Exercise `scripts/agent.py test temporal`
and the applicable runner contract before relying on a new report.
