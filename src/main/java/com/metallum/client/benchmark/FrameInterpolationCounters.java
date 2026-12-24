package com.metallum.client.benchmark;

/** Selector ABI shared with metallum_frame_interpolation_telemetry_counter_v1 in FiTelemetry.swift. */
final class FrameInterpolationCounters {
    private FrameInterpolationCounters() {}

    static final int FI_TRANSPORT_ACCEPTED_PAIRS = 0;
    static final int FI_TRANSPORT_GENERATED_PRESENTATIONS = 1;
    static final int FI_TRANSPORT_REAL_PRESENTATIONS = 2;
    static final int FI_TRANSPORT_DROPPED_GENERATED_LATE = 3;
    static final int FI_TRANSPORT_BACKPRESSURE_DROPS = 4;
    static final int FI_TRANSPORT_SOURCE_ATTEMPTS = 5;
    static final int FI_TRANSPORT_SCHEDULER_ACCEPTED = 6;
    static final int FI_TRANSPORT_SCHEDULER_WARMING = 7;
    static final int FI_TRANSPORT_SCHEDULER_TOO_SLOW = 8;
    static final int FI_TRANSPORT_SCHEDULER_TOO_FAST = 9;
    static final int FI_TRANSPORT_COORDINATOR_REAL_ONLY = 10;
    static final int FI_TRANSPORT_INTERPOLATION_FAILURES = 11;
    static final int FI_TRANSPORT_RAW_CADENCE_TOO_SLOW = 12;
    static final int FI_TRANSPORT_SOURCE_DELTA_NANOS = 13;
    static final int FI_TRANSPORT_SOURCE_DELTA_SAMPLES = 14;
    static final int FI_TRANSPORT_OUT_OF_ORDER_PRESENTATIONS = 15;
    static final int FI_TRANSPORT_TARGET_MISSES = 16;
    static final int FI_TRANSPORT_TIMED_INTERVALS = 17;
    static final int FI_TRANSPORT_TIMED_INTERVAL_NANOS = 18;
    static final int FI_TRANSPORT_GENERATED_TO_REAL_INTERVALS = 19;
    static final int FI_TRANSPORT_GENERATED_TO_REAL_NANOS = 20;
    static final int FI_TRANSPORT_GENERATED_TO_REAL_MISSES = 21;
    static final int FI_TRANSPORT_REAL_TO_GENERATED_INTERVALS = 22;
    static final int FI_TRANSPORT_REAL_TO_GENERATED_NANOS = 23;
    static final int FI_TRANSPORT_REAL_TO_GENERATED_MISSES = 24;
    static final int FI_TRANSPORT_TARGET_120_INTERVALS = 25;
    static final int FI_TRANSPORT_TARGET_80_INTERVALS = 26;
    static final int FI_TRANSPORT_TARGET_60_INTERVALS = 27;
    static final int FI_TRANSPORT_INTERVALS_OVER_22_MS = 28;
    static final int FI_TRANSPORT_TIMED_TARGET_NANOS = 29;
    static final int FI_TRANSPORT_TIMED_MEAN_SLACK_NANOS = 30;
    static final int FI_TRANSPORT_SEVERE_LATE_INTERVALS = 31;
    static final int FI_TRANSPORT_RETARGET_BOUNDARIES = 32;
    static final int FI_TRANSPORT_ADMISSION_WAITS = 33;
    static final int FI_TRANSPORT_ADMISSION_WAIT_NANOS = 34;
    static final int FI_TRANSPORT_SEVERE_GENERATED_TO_REAL = 35;
    static final int FI_TRANSPORT_SEVERE_REAL_TO_GENERATED = 36;
    static final int FI_TRANSPORT_GATE_RELEASES = 37;
    static final int FI_TRANSPORT_GATE_LATENESS_NANOS = 38;
    static final int FI_TRANSPORT_GATE_LATENESS_MAX_NANOS = 39;
    static final int FI_TRANSPORT_GENERATED_DRAWABLE_WAIT_SAMPLES = 40;
    static final int FI_TRANSPORT_GENERATED_DRAWABLE_WAIT_NANOS = 41;
    static final int FI_TRANSPORT_GENERATED_DRAWABLE_WAIT_MAX_NANOS = 42;
    static final int FI_TRANSPORT_REAL_DRAWABLE_WAIT_SAMPLES = 43;
    static final int FI_TRANSPORT_REAL_DRAWABLE_WAIT_NANOS = 44;
    static final int FI_TRANSPORT_REAL_DRAWABLE_WAIT_MAX_NANOS = 45;
    static final int FI_TRANSPORT_REAL_ONLY_PRESENTATIONS = 46;
    static final int FI_TRANSPORT_RENDERER_GPU_SAMPLES = 47;
    static final int FI_TRANSPORT_RENDERER_GPU_NANOS = 48;
    static final int FI_TRANSPORT_FI_GPU_SAMPLES = 49;
    static final int FI_TRANSPORT_FI_GPU_NANOS = 50;
    static final int FI_TRANSPORT_PRESENTER_GPU_SAMPLES = 51;
    static final int FI_TRANSPORT_PRESENTER_GPU_NANOS = 52;
    static final int FI_TRANSPORT_SOURCE_MEAN_NANOS = 53;
    static final int FI_TRANSPORT_SOURCE_STDDEV_NANOS = 54;
    static final int FI_TRANSPORT_RENDERER_REUSE_WAIT_SAMPLES = 55;
    static final int FI_TRANSPORT_RENDERER_REUSE_WAIT_NANOS = 56;
    static final int FI_TRANSPORT_PRESENTER_READY_WAIT_SAMPLES = 57;
    static final int FI_TRANSPORT_PRESENTER_READY_WAIT_NANOS = 58;
    static final int FI_TRANSPORT_PRESENTER_MIDPOINT_WAIT_SAMPLES = 59;
    static final int FI_TRANSPORT_PRESENTER_MIDPOINT_WAIT_NANOS = 60;
    static final int FI_TRANSPORT_PRESENTER_FULL_SPAN_SAMPLES = 61;
    static final int FI_TRANSPORT_PRESENTER_FULL_SPAN_NANOS = 62;
    static final int FI_TRANSPORT_GPU_TIMING_PROBE_MISSES = 63;
    static final int FI_TRANSPORT_PRIMING_PAIRS = 64;
    static final int FI_TRANSPORT_GENERATED_DEADLINE_MISSES = 65;
    static final int FI_TRANSPORT_GENERATED_PRESENTATION_FAILURES = 66;
    static final int FI_TRANSPORT_STALE_PLAN_FAILURES = 67;
    static final int FI_TRANSPORT_ADMISSION_FAILURES = 68;
    static final int FI_TRANSPORT_GENERATED_PRESENTER_GPU_FAILURES = 69;
    static final int FI_TRANSPORT_PRODUCTION_SETUP_FAILURES = 70;
    static final int FI_TRANSPORT_SOURCE_PRODUCER_GPU_FAILURES = 71;
    static final int FI_TRANSPORT_MANDATORY_REAL_PRESENTATION_FAILURES = 72;
    static final int FI_TRANSPORT_QUALIFIED_PAIRS_COMPLETED = 73;
    static final int FI_TRANSPORT_COUNTER_COUNT = 74;
    static final int SOURCE_CAP_PHASE_FRAMES = 300;
    static final int[] FI_SOURCE_CAP_PHASE_COUNTERS = {
            FI_TRANSPORT_ACCEPTED_PAIRS,
            FI_TRANSPORT_GENERATED_PRESENTATIONS,
            FI_TRANSPORT_REAL_PRESENTATIONS,
            FI_TRANSPORT_REAL_ONLY_PRESENTATIONS,
            FI_TRANSPORT_BACKPRESSURE_DROPS,
            FI_TRANSPORT_SOURCE_ATTEMPTS,
            FI_TRANSPORT_SCHEDULER_ACCEPTED,
            FI_TRANSPORT_SCHEDULER_WARMING,
            FI_TRANSPORT_SCHEDULER_TOO_SLOW,
            FI_TRANSPORT_COORDINATOR_REAL_ONLY,
            FI_TRANSPORT_RAW_CADENCE_TOO_SLOW,
            FI_TRANSPORT_SOURCE_DELTA_NANOS,
            FI_TRANSPORT_SOURCE_DELTA_SAMPLES,
            FI_TRANSPORT_TARGET_MISSES,
            FI_TRANSPORT_TIMED_INTERVALS,
            FI_TRANSPORT_TIMED_INTERVAL_NANOS,
            FI_TRANSPORT_GENERATED_TO_REAL_MISSES,
            FI_TRANSPORT_REAL_TO_GENERATED_MISSES,
            FI_TRANSPORT_GENERATED_DRAWABLE_WAIT_SAMPLES,
            FI_TRANSPORT_GENERATED_DRAWABLE_WAIT_NANOS,
            FI_TRANSPORT_REAL_DRAWABLE_WAIT_SAMPLES,
            FI_TRANSPORT_REAL_DRAWABLE_WAIT_NANOS,
            FI_TRANSPORT_RENDERER_GPU_SAMPLES,
            FI_TRANSPORT_RENDERER_GPU_NANOS,
            FI_TRANSPORT_FI_GPU_SAMPLES,
            FI_TRANSPORT_FI_GPU_NANOS
    };
    static final String[] FI_SOURCE_CAP_PHASE_COUNTER_NAMES = {
            "accepted_pairs", "generated", "real", "real_only", "backpressure",
            "published_source_tickets", "scheduler_accepted", "scheduler_warming",
            "scheduler_too_slow", "coordinator_real_only", "raw_cadence_too_slow",
            "source_delta_nanos", "source_delta_samples", "target_misses",
            "on_glass_intervals", "on_glass_interval_nanos", "generated_to_real_misses",
            "real_to_generated_misses", "generated_drawable_wait_samples",
            "generated_drawable_wait_nanos", "real_drawable_wait_samples",
            "real_drawable_wait_nanos", "renderer_gpu_samples", "renderer_gpu_nanos",
            "fi_gpu_samples", "fi_gpu_nanos"
    };
}
