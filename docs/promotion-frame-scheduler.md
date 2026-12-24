# Presentation pacing

`MetallumExtendedProMotionScheduler` schedules real-only presentation and
coordinates optional generated/real pairs with the native Frame Interpolation
coordinator. The scheduler is associated with the `CAMetalLayer`. AppKit display
and window changes update its refresh range, fullscreen and backing state.
Changing the display contract invalidates pacing plans from the prior display
generation.

With VSync and fullscreen variable refresh, the scheduler can request adaptive
timed presentation. A fixed-refresh or windowed session uses the fixed-display
contract and quantizes the reported goal to panel cadence. With VSync disabled,
ordinary frames present without a scheduler-imposed delay.
`METALLUM_PROMOTION_SCHEDULER=0` selects the legacy presentation path.

## Apple MetalFX Frame Interpolation diagnostics

FI is retired from gameplay. There is no FI setting in normal builds. The historical Temporal + FI option
used a custom effect that has been removed. Its saved `frameGeneration` key
is ignored. The only generator is Apple's `MTLFXFrameInterpolator`.
See the [decision and gameplay results](../OptimizationHistory.md#apple-fi-20261213).
The v3 input modes are linked fixed Temporal (0), standalone FI followed by
Spatial (1) and linked dynamic Temporal (3). The factory rejects 2 and 4.

Frame Interpolation is gated by
`-Dmetallum.frameInterpolation.experimental=true` for saved requests and by
renderer and hardware admission. Gameplay also needs a Manual profile, a
saved FI request, VSync, a supported scaler and an active, unthrottled world
on a display running at 60 Hz or more. Balance and Performance use real frames.

With the MacLuma FPS limit enabled, `ManualFiPacing` first checks whether a
temporary source cap can improve the displayed rate. When it is disabled,
Minecraft's own limit still applies and the native scheduler uses measured
source intervals. The saved FPS target can still steer Dynamic Temporal.
Changing the internal scale changes the world rendering cost. The active
Temporal FI paths size interpolation at the **upscaled world output**.
Changing the output height in `MetalFxRenderSettings` also changes that cost.

An admitted pair uses real-frame cadence and the active display contract. The
coordinator can send a generated drawable first and use an absolute Mach-time
deadline on its dedicated presentation worker for the corresponding real
drawable. It reserves the real drawable first. The generated surface and
the GPU completion signal can arrive in either order. Only the presentation
worker waits, with one shared deadline. It can discard a late generated
member, one with an obsolete display plan or one whose drawable is unavailable.
Presentation still attempts the real frame.

## Metrics and validation

The GPU timing report includes `extended_promotion_scheduler` with scheduler
mode, display generation, timing requests, presentation counters and physical
interval samples. Use the drawable's `presentedTime` to count frames shown on the panel. Distinguish real-only,
generated and the paired real member. Compare intervals within the same
display generation and `on_panel_interval_epoch`. The diagnostic
`METALLUM_BENCHMARK_PANEL_INTERVALS=1` adds a ring of physical intervals to the
benchmark report.

For a gameplay trace, use the normal saved scaler and game settings. The
`--fi-validation` runner explicitly selects a benchmark override. Its fixed
Temporal setup does not exercise Manual admission or Dynamic Temporal recovery.
Record the effective extents, source limit, throttle reason and actual movement.
Compare FI on and off for the same route, including the first seconds after
load changes. Report the real rate separately from all displayed frames.

- `accepted_pairs` counts submissions. It includes `priming_pairs` used to
  rebuild history. Even a completed qualified output can miss its deadline.
- `backpressure_drops` counts pressure events at multiple sites. One event
  need not represent a lost presentation.
- For counts by phase, merge `on_panel_recent_endpoints` by cumulative
  `on_panel_endpoint_samples` index. Verify overlaps, coverage, callback
  discards and monotonic timestamps. Kind 1 is generated, 0 and 2 are real.
  Spanning a scheduler reset with an interval can distort the low percentiles.
  Omit a route-wide low if the continuous intervals do not cover the route.

`frameInterpolationValidation` exercises the native scheduler and FI policy.
To evaluate real pacing, measure actual intervals and real/generated rates
under a controlled route and display mode. Display transitions, UI, camera
motion, world changes and resource reloads exercise distinct history and
presentation transitions. See [Benchmarking](BENCHMARKING.md).
