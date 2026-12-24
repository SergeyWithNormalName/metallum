# Performance and profiling

Use [Benchmarking](BENCHMARKING.md) for fixtures, settings, run isolation and
acceptance. Check [Optimization History](../OptimizationHistory.md) before
revisiting an experiment.

- The launcher passes `METALLUM_GPU_TIMING=1` to the client for native GPU
  timing. Read GPU frame times, CPU submission times, pacing and FPS lows
  together and verify admission of the requested renderer.
- Launcher flag `METALLUM_L2_TIMING_DETAIL=1` enables the client's
  `METALLUM_GPU_TIMING_DETAIL=1`. The extra encoder boundaries are for stage
  attribution. Use production timing for acceptance comparisons.
- For physical pacing, read `extended_promotion_scheduler` and compare within
  the same display generation and interval epoch. Top-level
  `present_interval_ms` reports CPU submission spacing.
