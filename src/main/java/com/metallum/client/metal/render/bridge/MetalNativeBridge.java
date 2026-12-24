package com.metallum.client.metal.render.bridge;

import com.metallum.client.hdr.EdrCapabilities;
import com.metallum.client.metal.render.mtl.*;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;

@Environment(EnvType.CLIENT)
public final class MetalNativeBridge {
    private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT;
    private static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG;
    private static final ValueLayout.OfFloat FLOAT = ValueLayout.JAVA_FLOAT;
    private static final ValueLayout.OfDouble DOUBLE = ValueLayout.JAVA_DOUBLE;
    private static final Linker LINKER = Linker.nativeLinker();
    private static final SymbolLookup LAB_LOOKUP;
    private static final int FRAME_INTERPOLATION_ADAPTIVE_SNAPSHOT_FIELDS = 30;
    private static final MemorySegment FRAME_INTERPOLATION_ADAPTIVE_SNAPSHOT_BUFFER =
            Arena.global().allocate(FRAME_INTERPOLATION_ADAPTIVE_SNAPSHOT_FIELDS * LONG.byteSize());

    static {
        try {
            SymbolLookup lookup = NativeLibraryResources.load();
            LAB_LOOKUP = lookup;


            createSystemDefaultDevice = downcall(lookup, "metallum_create_system_default_device", FunctionDescriptor.of(ValueLayout.ADDRESS));
            copyDeviceName = downcall(lookup, "metallum_copy_device_name", FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG));
            NSWindowBackingScaleFactor = downcall(lookup, "metallum_NSWindow_backingScaleFactor", FunctionDescriptor.of(DOUBLE, ValueLayout.ADDRESS));
            createEdrMonitor = downcallWithoutCritical(lookup, "metallum_create_edr_monitor", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            EDRMonitorQuery = downcallWithoutCritical(
                    lookup,
                    "metallum_EDRMonitor_query",
                    FunctionDescriptor.of(LONG, ValueLayout.ADDRESS)
            );
            rendererCapabilitiesV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_renderer_capabilities_v1",
                    FunctionDescriptor.of(LONG, ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            );
            createMetalLayer = downcall(lookup, "metallum_create_metal_layer", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, DOUBLE));
            fullscreenCreate = downcallWithoutCritical(lookup, "metallum_fullscreen_create", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            fullscreenSet = downcall(lookup, "metallum_fullscreen_set", FunctionDescriptor.of(INT, ValueLayout.ADDRESS, INT));
            fullscreenToggle = downcall(lookup, "metallum_fullscreen_toggle", FunctionDescriptor.of(INT, ValueLayout.ADDRESS));
            fullscreenQuery = downcallWithoutCritical(lookup, "metallum_fullscreen_query", FunctionDescriptor.of(LONG, ValueLayout.ADDRESS));
            fullscreenRelease = downcall(lookup, "metallum_fullscreen_release", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
            NSViewSetMetalLayer = downcall(lookup, "metallum_NSView_setMetalLayer", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            NSViewClearLayer = downcall(lookup, "metallum_NSView_clearLayer", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
            setDebugLabelsEnabled = downcall(lookup, "metallum_set_debug_labels_enabled", FunctionDescriptor.ofVoid(INT));
            consumeDrsCompletedFrameTimeSeconds = downcallWithoutCritical(
                    lookup,
                    "metallum_drs_consume_completed_frame_time_seconds",
                    FunctionDescriptor.of(DOUBLE)
            );
            renderWaitBegin = optionalDowncallWithoutCritical(
                    lookup, "metallum_render_wait_begin_v1", FunctionDescriptor.ofVoid());
            renderWaitEnd = optionalDowncallWithoutCritical(
                    lookup, "metallum_render_wait_end_v1", FunctionDescriptor.of(LONG));
            setGpuTimingBenchmarkState = downcall(
                    lookup,
                    "metallum_gpu_timing_set_benchmark_state",
                    FunctionDescriptor.ofVoid(INT, INT, ValueLayout.ADDRESS)
            );
            closedMeasurementStatusV1 = downcallWithoutCritical(
                    lookup, "metallum_gpu_timing_closed_measurement_status_v1",
                    FunctionDescriptor.of(INT, INT, LONG)
            );
            recordJavaWorkload = downcall(
                    lookup,
                    "metallum_gpu_timing_record_java_workload",
                    FunctionDescriptor.ofVoid(
                            ValueLayout.ADDRESS,
                            LONG,
                            LONG,
                            LONG,
                            LONG,
                            LONG,
                            LONG,
                            LONG
                    )
            );
            validateFrameGraphV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_validate_frame_graph_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            validateFrameStateV4 = downcallWithoutCritical(
                    lookup,
                    "metallum_validate_frame_state_v4",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            setFrameStateV4 = downcallWithoutCritical(
                    lookup,
                    "metallum_set_frame_state_v4",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            setGeometryPresentFrameStateV1 = optionalDowncallWithoutCritical(
                    lookup,
                    "metallum_set_geometry_present_frame_state_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            lightingBatchAbiVersionV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_lighting_batch_abi_version_v1",
                    FunctionDescriptor.of(INT)
            );
            lightingLayoutV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_lighting_layout_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            lightingCreateContextV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_lighting_create_context_v1",
                    FunctionDescriptor.of(
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            LONG,
                            INT,
                            INT,
                            INT,
                            INT,
                            INT
                    )
            );
            lightingReleaseContextV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_lighting_release_context_v1",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)
            );
            lightingContextBufferV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_lighting_context_buffer_v1",
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, INT)
            );
            lightingContextBufferBytesV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_lighting_context_buffer_bytes_v1",
                    FunctionDescriptor.of(LONG, ValueLayout.ADDRESS, INT)
            );
            lightingUploadAndBuildV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_lighting_upload_and_build_v1",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            LONG
                    )
            );
            lightingLastCompletedStatsV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_lighting_last_completed_stats_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            voxelAbiVersionV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_voxel_abi_version_v1",
                    FunctionDescriptor.of(INT)
            );
            voxelLayoutV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_voxel_layout_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            voxelCreateContextV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_voxel_create_context_v1",
                    FunctionDescriptor.of(
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            LONG,
                            LONG,
                            LONG,
                            ValueLayout.ADDRESS,
                            LONG,
                            INT,
                            INT,
                            LONG
                    )
            );
            voxelReleaseContextV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_voxel_release_context_v1",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)
            );
            voxelContextBufferV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_voxel_context_buffer_v1",
                    FunctionDescriptor.of(
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, INT, INT
                    )
            );
            voxelContextBufferBytesV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_voxel_context_buffer_bytes_v1",
                    FunctionDescriptor.of(LONG, ValueLayout.ADDRESS, INT, INT)
            );
            voxelUploadApplyV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_voxel_upload_apply_v1",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            LONG
                    )
            );
            voxelLastCompletedStatsV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_voxel_last_completed_stats_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            voxelDebugChecksumV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_voxel_debug_checksum_v1",
                    FunctionDescriptor.of(
                            INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, INT, INT
                    )
            );
            voxelDebugReadbackV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_voxel_debug_readback_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            dynamicShadowAbiVersionV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_dynamic_shadow_abi_version_v1",
                    FunctionDescriptor.of(INT)
            );
            dynamicShadowLayoutV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_dynamic_shadow_layout_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            dynamicShadowCreateContextV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_dynamic_shadow_create_context_v1",
                    FunctionDescriptor.of(
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, LONG
                    )
            );
            dynamicShadowReleaseContextV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_dynamic_shadow_release_context_v1",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)
            );
            dynamicShadowEncodeV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_dynamic_shadow_encode_v1",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            LONG
                    )
            );
            dynamicShadowUploadShapesV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_dynamic_shadow_upload_shapes_v1",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            LONG,
                            ValueLayout.ADDRESS,
                            LONG,
                            ValueLayout.ADDRESS,
                            LONG,
                            ValueLayout.ADDRESS,
                            LONG
                    )
            );
            encodeTemporalDiagnosticsV3 = downcallWithoutCritical(
                    lookup,
                    "metallum_encode_temporal_diagnostics_v3",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            LONG
                    )
            );
            commitEntityVelocityReplay = downcallWithoutCritical(
                    lookup,
                    "metallum_commit_entity_velocity_replay",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            INT
                    )
            );
            initPipelines = downcallWithoutCritical(
                    lookup,
                    "metallum_init_pipelines",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS)
            );
            preheatTemporalDynamicWorkspace = downcallWithoutCritical(
                    lookup,
                    "metallum_preheat_temporal_dynamic_workspace_v2",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            INT,
                            INT,
                            INT,
                            ValueLayout.ADDRESS
                    )
            );
            releaseDeviceCaches = downcall(lookup, "metallum_release_device_caches", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));

            giFieldAbiVersionV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_field_abi_version_v1",
                    FunctionDescriptor.of(INT)
            );
            giFieldLayoutV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_field_layout_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            giFieldCreateContextV1 = downcall(
                    lookup,
                    "metallum_gi_field_create_context_v1",
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            giFieldUploadOnceV1 = downcall(
                    lookup,
                    "metallum_gi_field_upload_once_v1",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            LONG,
                            ValueLayout.ADDRESS,
                            LONG,
                            ValueLayout.ADDRESS,
                            LONG,
                            ValueLayout.ADDRESS,
                            LONG
                    )
            );
            giFieldAwaitReadyV1 = downcall(
                    lookup,
                    "metallum_gi_field_await_ready_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            giFieldResetV1 = downcall(
                    lookup,
                    "metallum_gi_field_reset_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            giFieldCaptureMipOnceV1 = downcall(
                    lookup,
                    "metallum_gi_field_capture_mip_once_v1",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            INT,
                            INT,
                            ValueLayout.ADDRESS,
                            LONG,
                            ValueLayout.ADDRESS,
                            LONG
                    )
            );
            giFieldGetStatsV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_field_get_stats_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            giFieldReleaseContextV1 = downcall(
                    lookup,
                    "metallum_gi_field_release_context_v1",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)
            );

            giSemanticAbiVersionV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_semantic_abi_version_v1",
                    FunctionDescriptor.of(INT)
            );
            giSemanticLayoutV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_semantic_layout_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            giSemanticCreateContextV1 = downcall(
                    lookup,
                    "metallum_gi_semantic_create_context_v1",
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            giSemanticUploadOnceV1 = downcall(
                    lookup,
                    "metallum_gi_semantic_upload_once_v1",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG
                    )
            );
            giSemanticAwaitReadyV1 = downcall(
                    lookup,
                    "metallum_gi_semantic_await_ready_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            giSemanticResetV1 = downcall(
                    lookup,
                    "metallum_gi_semantic_reset_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG, LONG, LONG, LONG)
            );
            giSemanticCaptureSliceOnceV1 = downcall(
                    lookup,
                    "metallum_gi_semantic_capture_slice_once_v1",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG
                    )
            );
            giSemanticGetStatsV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_semantic_get_stats_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            giSemanticReleaseContextV1 = downcall(
                    lookup,
                    "metallum_gi_semantic_release_context_v1",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)
            );

            giDirectSourceAbiVersionV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_direct_source_abi_version_v1",
                    FunctionDescriptor.of(INT)
            );
            giDirectDebugProbeAbiVersionV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_direct_debug_probe_abi_version_v1",
                    FunctionDescriptor.of(INT)
            );
            giDirectDebugProbeLayoutV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_direct_debug_probe_layout_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            giDirectSourceLayoutV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_direct_source_layout_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            giDirectSourceCreateContextV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_direct_source_create_context_v1",
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            giDirectSourceEncodeDirtyV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_direct_source_encode_dirty_v1",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, LONG, ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG, ValueLayout.ADDRESS, LONG
                    )
            );
            giDirectSourceAwaitReadyV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_direct_source_await_ready_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            giDirectSourceRelabelV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_direct_source_relabel_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            giDirectSourceResetV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_direct_source_reset_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG, LONG, LONG, LONG, LONG, LONG)
            );
            giDirectSourceCaptureSliceOnceV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_direct_source_capture_slice_once_v1",
                    FunctionDescriptor.of(
                            INT, ValueLayout.ADDRESS, INT, INT,
                            ValueLayout.ADDRESS, LONG, ValueLayout.ADDRESS, LONG
                    )
            );
            giDirectBeginDebugProbeV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_direct_begin_debug_probe_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            giDirectPollDebugProbeV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_direct_poll_debug_probe_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            giDirectSourceGetStatsV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_direct_source_get_stats_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            giDirectSourcePublishSchedulerV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_direct_source_publish_scheduler_v1",
                    FunctionDescriptor.of(
                            INT, ValueLayout.ADDRESS, LONG, LONG, LONG, LONG, LONG
                    )
            );
            giDirectSourceReleaseContextV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_direct_source_release_context_v1",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)
            );

            giTransportAbiVersionV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_transport_abi_version_v1",
                    FunctionDescriptor.of(INT)
            );
            giTransportLayoutV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_transport_layout_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            giTransportCreateContextV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_transport_create_context_v1",
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            giTransportAttachTelemetryV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_transport_attach_telemetry_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            );
            giTransportEncodeFrozenV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_transport_encode_frozen_v1",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG
                    )
            );
            giTransportAwaitReadyV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_transport_await_ready_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            giTransportGetStatsV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_transport_get_stats_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            giTransportReportStaleV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_transport_report_stale_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS)
            );
            giTransportCaptureVolumeOnceV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_transport_capture_volume_once_v1",
                    FunctionDescriptor.of(
                            INT, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG
                    )
            );
            giTransportBeginDebugCaptureV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_transport_begin_debug_capture_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS)
            );
            giTransportPollDebugCaptureV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_transport_poll_debug_capture_v1",
                    FunctionDescriptor.of(
                            INT, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG,
                            ValueLayout.ADDRESS, LONG
                    )
            );
            giTransportReleaseContextV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_transport_release_context_v1",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)
            );
            giLiveAbiVersionV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_live_abi_version_v1",
                    FunctionDescriptor.of(INT)
            );
            giLiveDebugProbeAbiVersionV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_live_debug_probe_abi_version_v1",
                    FunctionDescriptor.of(INT)
            );
            giLiveDebugProbeLayoutV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_live_debug_probe_layout_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            giLiveLayoutV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_live_layout_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            giLiveCreateContextV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_live_create_context_v1",
                    FunctionDescriptor.of(
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, LONG
                    )
            );
            giLiveInvalidateV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_live_invalidate_v1",
                    FunctionDescriptor.of(
                            INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG
                    )
            );
            giLiveDiscardReceiverHistoryV1 = downcallWithoutCritical(
                    lookup, "metallum_gi_live_discard_receiver_history_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, INT, LONG)
            );
            giLiveEncodeCascadeV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_live_encode_cascade_v1",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, INT,
                            ValueLayout.ADDRESS, LONG, ValueLayout.ADDRESS, LONG
                    )
            );
            giLiveBeginDebugProbeV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_live_begin_debug_probe_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            giLivePollDebugProbeV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_live_poll_debug_probe_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            giLiveBindVertexV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_live_bind_vertex_v1",
                    FunctionDescriptor.of(
                            INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, INT, INT, LONG, LONG, LONG
                    )
            );
            giLiveGetStatsV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_live_get_stats_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            giLiveReleaseContextV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_live_release_context_v1",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)
            );
            giReceiverAbiVersionV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_receiver_abi_version_v1",
                    FunctionDescriptor.of(INT)
            );
            giReceiverLayoutV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_receiver_layout_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            giReceiverCreateContextV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_receiver_create_context_v1",
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            );
            giReceiverBindVertexV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_receiver_bind_vertex_v1",
                    FunctionDescriptor.of(
                            INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, INT, INT
                    )
            );
            giReceiverGetStatsV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_receiver_get_stats_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            giReceiverReleaseContextV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_gi_receiver_release_context_v1",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)
            );

            radianceContextCreate = downcall(
                    lookup,
                    "metallum_radiance_context_create",
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            radianceContextUploadSourceFrozen = downcall(
                    lookup,
                    "metallum_radiance_context_upload_source_frozen",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            LONG,
                            INT,
                            INT,
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            FLOAT,
                            FLOAT,
                            INT
                    )
            );
            radianceContextBindVertexResources = downcall(
                    lookup,
                    "metallum_radiance_context_bind_vertex_resources",
                    FunctionDescriptor.of(
                            INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, INT
                    )
            );
            radianceContextGetStats = downcall(
                    lookup,
                    "metallum_radiance_context_get_stats",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            );
            radianceContextBuildStatus = downcall(
                    lookup,
                    "metallum_radiance_context_build_status",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS)
            );
            radianceContextDestroy = downcall(
                    lookup,
                    "metallum_radiance_context_destroy",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)
            );

            MTLDeviceMaxMemoryAllocationSize = downcall(lookup, "metallum_MTLDevice_maxMemoryAllocationSize", FunctionDescriptor.of(LONG, ValueLayout.ADDRESS));
            MTLDeviceSupports32BitFloatFiltering = downcall(
                    lookup,
                    "metallum_MTLDevice_supports32BitFloatFiltering",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS)
            );
            MTLFXSpatialScalerSupportsDevice = downcall(
                    lookup,
                    "metallum_MTLFXSpatialScaler_supportsDevice",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS)
            );
            MTLDeviceMakeCommandQueue = downcall(
                    lookup,
                    "metallum_MTLDevice_makeCommandQueue",
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            );
            MTLCommandQueueMakeCommandBuffer = downcall(lookup, "metallum_MTLCommandQueue_makeCommandBuffer", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MTLCommandBufferCommit = downcall(lookup, "metallum_MTLCommandBuffer_commit", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
            createSemaphore = downcall(lookup, "metallum_create_semaphore", FunctionDescriptor.of(ValueLayout.ADDRESS));
            MTLCommandBufferCommitWithSignal = downcall(lookup, "metallum_MTLCommandBuffer_commitWithSignal", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            frameInterpolationCreateV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_frame_interpolation_create_v1",
                    FunctionDescriptor.of(
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            INT,
                            INT,
                            LONG,
                            LONG
                    )
            );
            frameInterpolationCreateV2 = downcallWithoutCritical(
                    lookup,
                    "metallum_frame_interpolation_create_v2",
                    FunctionDescriptor.of(
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            INT,
                            INT,
                            INT,
                            INT,
                            LONG,
                            LONG
                    )
            );
            frameInterpolationCreateV3 = downcallWithoutCritical(
                    lookup,
                    "metallum_frame_interpolation_create_v3",
                    FunctionDescriptor.of(
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            INT, INT, INT, INT, LONG, LONG, INT
                    )
            );
            frameInterpolationPrepareV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_frame_interpolation_prepare_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, ValueLayout.ADDRESS)
            );
            frameInterpolationPrepareV2 = downcallWithoutCritical(
                    lookup,
                    "metallum_frame_interpolation_prepare_v2",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            LONG,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            INT,
                            INT,
                            INT,
                            INT,
                            INT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            ValueLayout.ADDRESS
                    )
            );
            frameInterpolationPublishCommittedV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_frame_interpolation_publish_committed_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            frameInterpolationCancelV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_frame_interpolation_cancel_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            frameInterpolationDrainV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_frame_interpolation_drain_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            frameInterpolationReleaseV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_frame_interpolation_release_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            frameInterpolationPresentedGeneratedCountV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_frame_interpolation_presented_generated_count_v1",
                    FunctionDescriptor.of(LONG)
            );
            frameInterpolationTelemetryCounterV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_frame_interpolation_telemetry_counter_v1",
                    FunctionDescriptor.of(LONG, INT)
            );
            frameInterpolationTimedIntervalPercentilesResetV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_frame_interpolation_timed_interval_percentiles_reset_v1",
                    FunctionDescriptor.ofVoid()
            );
            frameInterpolationTimedIntervalPercentileV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_frame_interpolation_timed_interval_percentile_v1",
                    FunctionDescriptor.of(LONG, INT)
            );
            frameInterpolationSourcePresentLatencyPercentileV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_frame_interpolation_source_present_latency_percentile_v1",
                    FunctionDescriptor.of(LONG, INT)
            );
            frameInterpolationAdaptiveSnapshotV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_frame_interpolation_adaptive_snapshot_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS)
            );
            frameInterpolationRuntimeStatusV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_frame_interpolation_runtime_status_v1",
                    FunctionDescriptor.of(LONG, ValueLayout.ADDRESS)
            );
            frameInterpolationManualSourceRateV1 = optionalDowncallWithoutCritical(
                    lookup,
                    "metallum_frame_interpolation_manual_source_rate_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, INT, INT, INT)
            );
            semaphoreWait = downcallWithoutCritical(lookup, "metallum_semaphore_wait", FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG));
            MTLCommandBufferIsCompleted = downcall(lookup, "metallum_MTLCommandBuffer_isCompleted", FunctionDescriptor.of(INT, ValueLayout.ADDRESS));
            MTLCommandBufferWaitUntilCompleted = downcallWithoutCritical(lookup, "metallum_MTLCommandBuffer_waitUntilCompleted", FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG));
            MTLCommandBufferPushDebugGroup = downcall(lookup, "metallum_MTLCommandBuffer_pushDebugGroup", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MTLCommandBufferPopDebugGroup = downcall(lookup, "metallum_MTLCommandBuffer_popDebugGroup", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
            MTLCommandBufferEncodeSodiumLightLegacyPatchBatch = downcallWithoutCritical(
                    lookup,
                    "metallum_MTLCommandBuffer_encodeSodiumLightLegacyPatchBatch_v1",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            LONG,
                            LONG
                    )
            );
            MTLCommandBufferMakeBlitCommandEncoder = downcall(lookup, "metallum_MTLCommandBuffer_makeBlitCommandEncoder", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MTLCommandBufferMakeTimedBlitCommandEncoderV1 = downcall(
                    lookup, "metallum_MTLCommandBuffer_makeTimedBlitCommandEncoder_v1",
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)
            );
            MTLCommandEncoderEndEncoding = downcall(lookup, "metallum_MTLCommandEncoder_endEncoding", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
            MTLBlitCommandEncoderCopyFromBufferToBuffer = downcall(
                    lookup,
                    "metallum_MTLBlitCommandEncoder_copyFromBufferToBuffer",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, ValueLayout.ADDRESS, LONG, LONG)
            );
            MTLBlitCommandEncoderCopyFromBufferToTexture = downcall(
                    lookup,
                    "metallum_MTLBlitCommandEncoder_copyFromBufferToTexture",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, ValueLayout.ADDRESS, LONG, LONG, LONG, LONG, LONG, LONG, LONG, LONG)
            );
            MTLBlitCommandEncoderCopyFromTextureToTexture = downcall(
                    lookup,
                    "metallum_MTLBlitCommandEncoder_copyFromTextureToTexture",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            LONG, LONG, LONG, LONG, LONG, LONG, LONG, LONG, LONG)
            );
            MTLBlitCommandEncoderCopyFromTextureToBuffer = downcall(
                    lookup,
                    "metallum_MTLBlitCommandEncoder_copyFromTextureToBuffer",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, LONG, LONG, LONG, LONG, LONG, LONG, LONG, LONG)
            );
            GiVisualImageCopy = downcall(
                    lookup, "metallum_gi_visual_image_copy_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, LONG, LONG, LONG, LONG)
            );
            MTLDeviceMakeDepthStencilState = downcall(lookup, "metallum_MTLDevice_makeDepthStencilState", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, INT));
            MTLCommandBufferMakeRenderCommandEncoder = downcall(
                    lookup,
                    "metallum_MTLCommandBuffer_makeRenderCommandEncoder",
                    FunctionDescriptor.of(
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            DOUBLE,
                            DOUBLE,
                            INT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            INT,
                            INT,
                            DOUBLE,
                            INT
                    )
            );
            MTLRenderCommandEncoderSetRenderPipelineState = downcall(lookup, "metallum_MTLRenderCommandEncoder_setRenderPipelineState", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MTLRenderCommandEncoderSetDepthStencilState = downcall(lookup, "metallum_MTLRenderCommandEncoder_setDepthStencilState", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MTLRenderCommandEncoderSetDepthBias = downcall(lookup, "metallum_MTLRenderCommandEncoder_setDepthBias", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, FLOAT, FLOAT, FLOAT));
            MTLRenderCommandEncoderSetFrontFacingWinding = downcall(lookup, "metallum_MTLRenderCommandEncoder_setFrontFacingWinding", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, LONG));
            MTLRenderCommandEncoderSetCullMode = downcall(lookup, "metallum_MTLRenderCommandEncoder_setCullMode", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, LONG));
            MTLRenderCommandEncoderSetTriangleFillMode = downcall(lookup, "metallum_MTLRenderCommandEncoder_setTriangleFillMode", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, LONG));
            MTLRenderCommandEncoderSetBuffer = downcall(lookup, "metallum_MTLRenderCommandEncoder_setBuffer", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, LONG, INT));
            MTLRenderCommandEncoderSetRegisteredBuffer = downcall(lookup, "metallum_MTLRenderCommandEncoder_setRegisteredBuffer", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, LONG, INT));
            MTLRenderCommandEncoderSetBufferOffset = downcall(lookup, "metallum_MTLRenderCommandEncoder_setBufferOffset", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, LONG, LONG, INT));
            MTLRenderCommandEncoderSetTexture = downcall(lookup, "metallum_MTLRenderCommandEncoder_setTexture", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, INT));
            MTLRenderCommandEncoderSetSampler = downcall(lookup, "metallum_MTLRenderCommandEncoder_setSampler", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, INT));
            MTLRenderCommandEncoderSetTextureAndSampler = downcall(lookup, "metallum_MTLRenderCommandEncoder_setTextureAndSampler", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, INT));
            MTLRenderCommandEncoderApplyResourceBindings = downcall(
                    lookup,
                    "metallum_MTLRenderCommandEncoder_applyResourceBindings_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            MTLRenderCommandEncoderSetScissorRect = downcall(lookup, "metallum_MTLRenderCommandEncoder_setScissorRect", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, LONG, LONG, LONG, LONG));
            MTLRenderCommandEncoderClearDraw = downcall(
                    lookup,
                    "metallum_MTLRenderCommandEncoder_clearDraw",
                    FunctionDescriptor.ofVoid(
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            DOUBLE,
                            DOUBLE,
                            INT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            INT,
                            DOUBLE,
                            INT, INT, INT, INT
                    )
            );
            MTLRenderCommandEncoderDrawPrimitives = downcall(lookup, "metallum_MTLRenderCommandEncoder_drawPrimitives", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, LONG, LONG, LONG, LONG, LONG));
            MTLRenderCommandEncoderDrawIndexedPrimitives = downcall(
                    lookup,
                    "metallum_MTLRenderCommandEncoder_drawIndexedPrimitives",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, LONG, LONG, LONG, ValueLayout.ADDRESS, LONG, LONG, LONG, LONG)
            );
            MTLRenderCommandEncoderMultiDrawIndexed = downcall(
                    lookup,
                    "metallum_MTLRenderCommandEncoder_multiDrawIndexed",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, LONG, LONG, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, LONG, LONG)
            );
            MTLRenderCommandEncoderDrawIndexedPrimitivesIndirect = downcall(
                    lookup,
                    "metallum_MTLRenderCommandEncoder_drawIndexedPrimitivesIndirect",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, LONG, LONG, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, LONG, LONG)
            );
            MTLRenderCommandEncoderDrawPrimitivesIndirect = downcall(
                    lookup,
                    "metallum_MTLRenderCommandEncoder_drawPrimitivesIndirect",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, LONG, ValueLayout.ADDRESS, LONG, LONG, LONG)
            );
            MTLRenderCommandEncoderDrawIndexedPrimitivesTriangleFan = downcallWithoutCritical(
                    lookup,
                    "metallum_MTLRenderCommandEncoder_drawIndexedPrimitivesTriangleFan",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, LONG, LONG, LONG, LONG, LONG, LONG)
            );
            MTLCommandBufferClearColorDepthTexturesRegion = downcall(
                    lookup,
                    "metallum_MTLCommandBuffer_clearColorDepthTexturesRegion",
                    FunctionDescriptor.ofVoid(
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            ValueLayout.ADDRESS,
                            DOUBLE,
                            INT,
                            INT,
                            INT,
                            INT,
                            ValueLayout.ADDRESS
                    )
            );
            MTLCommandBufferEncodePresentTextureToDrawable = downcallWithoutCritical(
                    lookup,
                    "metallum_MTLCommandBuffer_encodePresentTextureToDrawable",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            INT,
                            INT,
                            INT,
                            INT,
                            INT,
                            FLOAT,
                            FLOAT,
                            FLOAT
                    )
            );
            publishTemporalFirstPersonDepth = downcallWithoutCritical(
                    lookup, "metallum_publish_temporal_first_person_depth",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            );
            MTLCommandBufferEncodeHdrUiBackdrop = downcallWithoutCritical(
                    lookup,
                    "metallum_MTLCommandBuffer_encodeHdrUiBackdrop",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            INT,
                            INT,
                            INT,
                            INT,
                            INT,
                            INT,
                            FLOAT,
                            FLOAT,
                            FLOAT
                    )
            );
            MTLRenderCommandEncoderEncodePreparedHdrUiBackdrop = downcallWithoutCritical(
                    lookup,
                    "metallum_MTLRenderCommandEncoder_encodePreparedHdrUiBackdrop",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            LONG,
                            LONG
                    )
            );
            MTLCommandBufferMaterializePreparedHdrUiBackdrop = downcallWithoutCritical(
                    lookup,
                    "metallum_MTLCommandBuffer_materializePreparedHdrUiBackdrop",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS
                    )
            );
            MTLCommandBufferEncodeCoherentMenuBlur = downcallWithoutCritical(
                    lookup,
                    "metallum_MTLCommandBuffer_encodeCoherentMenuBlur",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            FLOAT,
                            FLOAT
                    )
            );
            MTLCommandBufferEncodeSpatialScreenshot = downcallWithoutCritical(
                    lookup,
                    "metallum_MTLCommandBuffer_encodeSpatialScreenshot",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            INT,
                            FLOAT
                    )
            );
            metallumSetPostProcessConfigV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_set_post_process_config_v1",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            INT,
                            FLOAT,
                            INT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            FLOAT
                    )
            );
            metallumSelectCachedLut3dV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_select_cached_lut_3d_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            metallumIsLut3dCachedV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_is_lut_3d_cached_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, LONG)
            );
            metallumUploadLut3dV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_upload_lut_3d_v1",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            LONG,
                            INT,
                            ValueLayout.ADDRESS,
                            INT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            FLOAT
                    )
            );
            metallumCacheLut3dV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_cache_lut_3d_v1",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            LONG,
                            INT,
                            ValueLayout.ADDRESS,
                            INT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            FLOAT,
                            FLOAT
                    )
            );
            metallumRenderStylePreviewV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_render_style_preview_v1",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            INT,
                            LONG,
                            LONG,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            INT
                    )
            );
            metallumCaptureLiveWorldPreviewV1 = downcallWithoutCritical(
                    lookup,
                    "metallum_capture_live_world_preview_v1",
                    FunctionDescriptor.of(
                            INT,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS,
                            INT,
                            INT,
                            FLOAT
                    )
            );
            createBuffer = downcall(lookup, "metallum_create_buffer", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, LONG));
            createStaticGeometryBuffer = downcall(
                    lookup,
                    "metallum_create_static_geometry_buffer",
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG)
            );
            createTexture2d = downcall(
                    lookup,
                    "metallum_create_texture_2d",
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, LONG, LONG, LONG, LONG, LONG, LONG, LONG, INT, ValueLayout.ADDRESS)
            );
            createTextureView = downcall(lookup, "metallum_create_texture_view", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, LONG));
            createBufferTextureView = downcall(
                    lookup,
                    "metallum_create_buffer_texture_view",
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, LONG, LONG, LONG, LONG)
            );
            createSampler = downcall(
                    lookup,
                    "metallum_create_sampler",
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG, LONG, LONG, LONG, LONG, LONG, INT, DOUBLE, DOUBLE)
            );
            MTLVertexDescriptorCreate = downcall(
                    lookup,
                    "metallum_MTLVertexDescriptor_create",
                    FunctionDescriptor.of(ValueLayout.ADDRESS)
            );
            MTLVertexDescriptorSetAttribute = downcall(
                    lookup,
                    "metallum_MTLVertexDescriptor_setAttribute",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, LONG, LONG, LONG, LONG)
            );
            MTLVertexDescriptorSetLayout = downcall(
                    lookup,
                    "metallum_MTLVertexDescriptor_setLayout",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, LONG, LONG, LONG, LONG)
            );
            MTLRenderPipelineDescriptorCreate = downcall(
                    lookup,
                    "metallum_MTLRenderPipelineDescriptor_create",
                    FunctionDescriptor.of(ValueLayout.ADDRESS)
            );
            createShaderFunction = downcallWithoutCritical(
                    lookup,
                    "metallum_create_shader_function",
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            );
            createTerrainShaderFunction = downcallWithoutCritical(
                    lookup, "metallum_create_terrain_shader_function_v1",
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS, INT, INT, INT)
            );
            createShaderFunctionsBatch = optionalDowncallWithoutCritical(
                    lookup, "metallum_create_shader_functions_batch_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, INT, ValueLayout.ADDRESS)
            );
            beginPreflightBinaryArchive = optionalDowncallWithoutCritical(
                    lookup, "metallum_preflight_binary_archive_begin_v1",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            );
            endPreflightBinaryArchive = optionalDowncallWithoutCritical(
                    lookup, "metallum_preflight_binary_archive_end_v1",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)
            );
            localGodRayDepthReductionPipelineCreate = optionalDowncallWithoutCritical(
                    lookup,
                    "metallum_local_god_ray_depth_reduction_pipeline_create",
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            );
            localGodRayDepthReductionEncode = optionalDowncallWithoutCritical(
                    lookup,
                    "metallum_local_god_ray_depth_reduction_encode",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                            LONG, LONG, LONG, LONG, LONG, LONG, LONG, LONG)
            );
            MTLRenderPipelineDescriptorSetCompiledFunctions = downcall(
                    lookup,
                    "metallum_MTLRenderPipelineDescriptor_setCompiledFunctions",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            );
            MTLRenderPipelineDescriptorSetVertexDescriptor = downcall(
                    lookup,
                    "metallum_MTLRenderPipelineDescriptor_setVertexDescriptor",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            );
            MTLRenderPipelineDescriptorSetAttachmentFormats = downcall(
                    lookup,
                    "metallum_MTLRenderPipelineDescriptor_setAttachmentFormats",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, LONG, LONG, LONG, LONG)
            );
            MTLRenderPipelineDescriptorSetBlendState = downcall(
                    lookup,
                    "metallum_MTLRenderPipelineDescriptor_setBlendState",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, INT, INT, LONG, LONG, LONG, LONG, LONG, LONG, LONG)
            );
            MTLDeviceMakeRenderPipelineState = downcallWithoutCritical(
                    lookup,
                    "metallum_MTLDevice_makeRenderPipelineState",
                    FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            );
            MTLDeviceMakeRenderPipelineStatesBatch = optionalDowncallWithoutCritical(
                    lookup, "metallum_MTLDevice_makeRenderPipelineStatesBatch_v1",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, INT, ValueLayout.ADDRESS)
            );
            configureLayer = downcallWithoutCritical(
                    lookup,
                    "metallum_configure_layer",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, DOUBLE, DOUBLE, INT, INT, FLOAT)
            );
            updateLayerContentsHeadroom = downcallWithoutCritical(
                    lookup,
                    "metallum_update_layer_contents_headroom",
                    FunctionDescriptor.of(INT, ValueLayout.ADDRESS, FLOAT)
            );
            releaseObject = downcall(lookup, "metallum_release_object", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
            releaseStaticGeometryBuffer = downcall(
                    lookup,
                    "metallum_release_static_geometry_buffer",
                    FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)
            );
            getBufferContents = downcall(lookup, "metallum_get_buffer_contents", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            createFence = downcall(lookup, "metallum_create_fence", FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MTLRenderCommandEncoderUpdateFence = downcall(lookup, "MTLRenderCommandEncoder_updateFence", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG));
            MTLRenderCommandEncoderWaitForFence = downcallWithoutCritical(lookup, "MTLRenderCommandEncoder_waitForFence", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, LONG));
            MTLBlitCommandEncoderUpdateFence = downcall(lookup, "MTLBlitCommandEncoder_updateFence", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
            MTLBlitCommandEncoderWaitForFence = downcallWithoutCritical(lookup, "MTLBlitCommandEncoder_waitForFence", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        } catch (IOException e) {
            throw new IllegalStateException("Failed to load Metal native bridge", e);
        }
    }

    private static final MethodHandle createSystemDefaultDevice;
    private static final MethodHandle copyDeviceName;
    private static final MethodHandle NSWindowBackingScaleFactor;
    private static final MethodHandle createEdrMonitor;
    private static final MethodHandle EDRMonitorQuery;
    private static final MethodHandle rendererCapabilitiesV1;
    private static final MethodHandle createMetalLayer;
    private static final MethodHandle fullscreenCreate;
    private static final MethodHandle fullscreenSet;
    private static final MethodHandle fullscreenToggle;
    private static final MethodHandle fullscreenQuery;
    private static final MethodHandle fullscreenRelease;
    private static final MethodHandle NSViewSetMetalLayer;
    private static final MethodHandle NSViewClearLayer;
    private static final MethodHandle setDebugLabelsEnabled;
    private static final MethodHandle consumeDrsCompletedFrameTimeSeconds;
    private static final MethodHandle renderWaitBegin;
    private static final MethodHandle renderWaitEnd;
    private static final MethodHandle setGpuTimingBenchmarkState;
    private static final MethodHandle closedMeasurementStatusV1;
    private static final MethodHandle recordJavaWorkload;
    private static final MethodHandle validateFrameGraphV1;
    private static final MethodHandle validateFrameStateV4;
    private static final MethodHandle setFrameStateV4;
    private static final MethodHandle setGeometryPresentFrameStateV1;
    private static final MethodHandle lightingBatchAbiVersionV1;
    private static final MethodHandle lightingLayoutV1;
    private static final MethodHandle lightingCreateContextV1;
    private static final MethodHandle lightingReleaseContextV1;
    private static final MethodHandle lightingContextBufferV1;
    private static final MethodHandle lightingContextBufferBytesV1;
    private static final MethodHandle lightingUploadAndBuildV1;
    private static final MethodHandle lightingLastCompletedStatsV1;
    private static final MethodHandle voxelAbiVersionV1;
    private static final MethodHandle voxelLayoutV1;
    private static final MethodHandle voxelCreateContextV1;
    private static final MethodHandle voxelReleaseContextV1;
    private static final MethodHandle voxelContextBufferV1;
    private static final MethodHandle voxelContextBufferBytesV1;
    private static final MethodHandle voxelUploadApplyV1;
    private static final MethodHandle voxelLastCompletedStatsV1;
    private static final MethodHandle voxelDebugChecksumV1;
    private static final MethodHandle voxelDebugReadbackV1;
    private static final MethodHandle dynamicShadowAbiVersionV1;
    private static final MethodHandle dynamicShadowLayoutV1;
    private static final MethodHandle dynamicShadowCreateContextV1;
    private static final MethodHandle dynamicShadowReleaseContextV1;
    private static final MethodHandle dynamicShadowEncodeV1;
    private static final MethodHandle dynamicShadowUploadShapesV1;
    private static final MethodHandle encodeTemporalDiagnosticsV3;
    private static final MethodHandle commitEntityVelocityReplay;
    private static final MethodHandle giFieldAbiVersionV1;
    private static final MethodHandle giFieldLayoutV1;
    private static final MethodHandle giFieldCreateContextV1;
    private static final MethodHandle giFieldUploadOnceV1;
    private static final MethodHandle giFieldAwaitReadyV1;
    private static final MethodHandle giFieldResetV1;
    private static final MethodHandle giFieldCaptureMipOnceV1;
    private static final MethodHandle giFieldGetStatsV1;
    private static final MethodHandle giFieldReleaseContextV1;
    private static final MethodHandle giSemanticAbiVersionV1;
    private static final MethodHandle giSemanticLayoutV1;
    private static final MethodHandle giSemanticCreateContextV1;
    private static final MethodHandle giSemanticUploadOnceV1;
    private static final MethodHandle giSemanticAwaitReadyV1;
    private static final MethodHandle giSemanticResetV1;
    private static final MethodHandle giSemanticCaptureSliceOnceV1;
    private static final MethodHandle giSemanticGetStatsV1;
    private static final MethodHandle giSemanticReleaseContextV1;
    private static final MethodHandle giDirectSourceAbiVersionV1;
    private static final MethodHandle giDirectDebugProbeAbiVersionV1;
    private static final MethodHandle giDirectDebugProbeLayoutV1;
    private static final MethodHandle giDirectSourceLayoutV1;
    private static final MethodHandle giDirectSourceCreateContextV1;
    private static final MethodHandle giDirectSourceEncodeDirtyV1;
    private static final MethodHandle giDirectSourceAwaitReadyV1;
    private static final MethodHandle giDirectSourceRelabelV1;
    private static final MethodHandle giDirectSourceResetV1;
    private static final MethodHandle giDirectSourceCaptureSliceOnceV1;
    private static final MethodHandle giDirectBeginDebugProbeV1;
    private static final MethodHandle giDirectPollDebugProbeV1;
    private static final MethodHandle giDirectSourceGetStatsV1;
    private static final MethodHandle giDirectSourcePublishSchedulerV1;
    private static final MethodHandle giDirectSourceReleaseContextV1;
    private static final MethodHandle giTransportAbiVersionV1;
    private static final MethodHandle giTransportLayoutV1;
    private static final MethodHandle giTransportCreateContextV1;
    private static final MethodHandle giTransportAttachTelemetryV1;
    private static final MethodHandle giTransportEncodeFrozenV1;
    private static final MethodHandle giTransportAwaitReadyV1;
    private static final MethodHandle giTransportGetStatsV1;
    private static final MethodHandle giTransportReportStaleV1;
    private static final MethodHandle giTransportCaptureVolumeOnceV1;
    private static final MethodHandle giTransportBeginDebugCaptureV1;
    private static final MethodHandle giTransportPollDebugCaptureV1;
    private static final MethodHandle giTransportReleaseContextV1;
    private static final MethodHandle giLiveAbiVersionV1;
    private static final MethodHandle giLiveDebugProbeAbiVersionV1;
    private static final MethodHandle giLiveDebugProbeLayoutV1;
    private static final MethodHandle giLiveLayoutV1;
    private static final MethodHandle giLiveCreateContextV1;
    private static final MethodHandle giLiveInvalidateV1;
    private static final MethodHandle giLiveDiscardReceiverHistoryV1;
    private static final MethodHandle giLiveEncodeCascadeV1;
    private static final MethodHandle giLiveBeginDebugProbeV1;
    private static final MethodHandle giLivePollDebugProbeV1;
    private static final MethodHandle giLiveBindVertexV1;
    private static final MethodHandle giLiveGetStatsV1;
    private static final MethodHandle giLiveReleaseContextV1;
    private static final MethodHandle giReceiverAbiVersionV1;
    private static final MethodHandle giReceiverLayoutV1;
    private static final MethodHandle giReceiverCreateContextV1;
    private static final MethodHandle giReceiverBindVertexV1;
    private static final MethodHandle giReceiverGetStatsV1;
    private static final MethodHandle giReceiverReleaseContextV1;
    private static final MethodHandle radianceContextCreate;
    private static final MethodHandle radianceContextUploadSourceFrozen;
    private static final MethodHandle radianceContextBindVertexResources;
    private static final MethodHandle radianceContextGetStats;
    private static final MethodHandle radianceContextBuildStatus;
    private static final MethodHandle radianceContextDestroy;
    private static final MethodHandle MTLDeviceMaxMemoryAllocationSize;
    private static final MethodHandle MTLDeviceSupports32BitFloatFiltering;
    private static final MethodHandle MTLFXSpatialScalerSupportsDevice;
    private static final MethodHandle MTLDeviceMakeCommandQueue;
    private static final MethodHandle MTLCommandQueueMakeCommandBuffer;
    private static final MethodHandle MTLCommandBufferCommit;
    private static final MethodHandle createSemaphore;
    private static final MethodHandle MTLCommandBufferCommitWithSignal;
    private static final MethodHandle frameInterpolationCreateV1;
    private static final MethodHandle frameInterpolationCreateV2;
    private static final MethodHandle frameInterpolationCreateV3;
    private static final MethodHandle frameInterpolationPrepareV1;
    private static final MethodHandle frameInterpolationPrepareV2;
    private static final MethodHandle frameInterpolationPublishCommittedV1;
    private static final MethodHandle frameInterpolationCancelV1;
    private static final MethodHandle frameInterpolationDrainV1;
    private static final MethodHandle frameInterpolationReleaseV1;
    private static final MethodHandle frameInterpolationPresentedGeneratedCountV1;
    private static final MethodHandle frameInterpolationTelemetryCounterV1;
    private static final MethodHandle frameInterpolationTimedIntervalPercentilesResetV1;
    private static final MethodHandle frameInterpolationTimedIntervalPercentileV1;
    private static final MethodHandle frameInterpolationSourcePresentLatencyPercentileV1;
    private static final MethodHandle frameInterpolationAdaptiveSnapshotV1;
    private static final MethodHandle frameInterpolationRuntimeStatusV1;
    private static final MethodHandle frameInterpolationManualSourceRateV1;
    private static final MethodHandle semaphoreWait;
    private static final MethodHandle MTLCommandBufferIsCompleted;
    private static final MethodHandle MTLCommandBufferWaitUntilCompleted;
    private static final MethodHandle MTLCommandBufferPushDebugGroup;
    private static final MethodHandle MTLCommandBufferPopDebugGroup;
    private static final MethodHandle MTLCommandBufferEncodeSodiumLightLegacyPatchBatch;
    private static final MethodHandle MTLCommandBufferMakeBlitCommandEncoder;
    private static final MethodHandle MTLCommandBufferMakeTimedBlitCommandEncoderV1;
    private static final MethodHandle MTLCommandEncoderEndEncoding;
    private static final MethodHandle MTLBlitCommandEncoderCopyFromBufferToBuffer;
    private static final MethodHandle MTLBlitCommandEncoderCopyFromBufferToTexture;
    private static final MethodHandle MTLBlitCommandEncoderCopyFromTextureToTexture;
    private static final MethodHandle MTLBlitCommandEncoderCopyFromTextureToBuffer;
    private static final MethodHandle GiVisualImageCopy;
    private static final MethodHandle MTLDeviceMakeDepthStencilState;
    private static final MethodHandle MTLCommandBufferMakeRenderCommandEncoder;
    private static final MethodHandle MTLRenderCommandEncoderSetRenderPipelineState;
    private static final MethodHandle MTLRenderCommandEncoderSetDepthStencilState;
    private static final MethodHandle MTLRenderCommandEncoderSetDepthBias;
    private static final MethodHandle MTLRenderCommandEncoderSetFrontFacingWinding;
    private static final MethodHandle MTLRenderCommandEncoderSetCullMode;
    private static final MethodHandle MTLRenderCommandEncoderSetTriangleFillMode;
    private static final MethodHandle MTLRenderCommandEncoderSetBuffer;
    private static final MethodHandle MTLRenderCommandEncoderSetRegisteredBuffer;
    private static final MethodHandle MTLRenderCommandEncoderSetBufferOffset;
    private static final MethodHandle MTLRenderCommandEncoderSetTexture;
    private static final MethodHandle MTLRenderCommandEncoderSetSampler;
    private static final MethodHandle MTLRenderCommandEncoderSetTextureAndSampler;
    private static final MethodHandle MTLRenderCommandEncoderApplyResourceBindings;
    private static final MethodHandle MTLRenderCommandEncoderSetScissorRect;
    private static final MethodHandle MTLRenderCommandEncoderClearDraw;
    private static final MethodHandle MTLRenderCommandEncoderDrawPrimitives;
    private static final MethodHandle MTLRenderCommandEncoderDrawIndexedPrimitives;
    private static final MethodHandle MTLRenderCommandEncoderMultiDrawIndexed;
    private static final MethodHandle MTLRenderCommandEncoderDrawIndexedPrimitivesTriangleFan;
    private static final MethodHandle MTLRenderCommandEncoderDrawIndexedPrimitivesIndirect;
    private static final MethodHandle MTLRenderCommandEncoderDrawPrimitivesIndirect;
    private static final MethodHandle MTLCommandBufferClearColorDepthTexturesRegion;
    private static final MethodHandle MTLCommandBufferEncodePresentTextureToDrawable;
    private static final MethodHandle publishTemporalFirstPersonDepth;
    private static final MethodHandle MTLCommandBufferEncodeHdrUiBackdrop;
    private static final MethodHandle MTLRenderCommandEncoderEncodePreparedHdrUiBackdrop;
    private static final MethodHandle MTLCommandBufferMaterializePreparedHdrUiBackdrop;
    private static final MethodHandle MTLCommandBufferEncodeCoherentMenuBlur;
    private static final MethodHandle MTLCommandBufferEncodeSpatialScreenshot;
    private static final MethodHandle metallumSetPostProcessConfigV1;
    private static final MethodHandle metallumSelectCachedLut3dV1;
    private static final MethodHandle metallumIsLut3dCachedV1;
    private static final MethodHandle metallumUploadLut3dV1;
    private static final MethodHandle metallumCacheLut3dV1;
    private static final MethodHandle metallumRenderStylePreviewV1;
    private static final MethodHandle metallumCaptureLiveWorldPreviewV1;
    private static final MethodHandle createBuffer;
    private static final MethodHandle createStaticGeometryBuffer;
    private static final MethodHandle createTexture2d;
    private static final MethodHandle createTextureView;
    private static final MethodHandle createBufferTextureView;
    private static final MethodHandle createSampler;
    private static final MethodHandle MTLVertexDescriptorCreate;
    private static final MethodHandle MTLVertexDescriptorSetAttribute;
    private static final MethodHandle MTLVertexDescriptorSetLayout;
    private static final MethodHandle MTLRenderPipelineDescriptorCreate;
    private static final MethodHandle createShaderFunction;
    private static final MethodHandle createTerrainShaderFunction;
    private static final MethodHandle createShaderFunctionsBatch;
    private static final MethodHandle beginPreflightBinaryArchive;
    private static final MethodHandle endPreflightBinaryArchive;
    private static final MethodHandle localGodRayDepthReductionPipelineCreate;
    private static final MethodHandle localGodRayDepthReductionEncode;
    private static final MethodHandle MTLRenderPipelineDescriptorSetCompiledFunctions;
    private static final MethodHandle MTLRenderPipelineDescriptorSetVertexDescriptor;
    private static final MethodHandle MTLRenderPipelineDescriptorSetAttachmentFormats;
    private static final MethodHandle MTLRenderPipelineDescriptorSetBlendState;
    private static final MethodHandle MTLDeviceMakeRenderPipelineState;
    private static final MethodHandle MTLDeviceMakeRenderPipelineStatesBatch;
    private static final MethodHandle configureLayer;
    private static final MethodHandle updateLayerContentsHeadroom;
    private static final MethodHandle releaseObject;
    private static final MethodHandle releaseStaticGeometryBuffer;
    private static final MethodHandle getBufferContents;
    private static final MethodHandle createFence;
    private static final MethodHandle MTLRenderCommandEncoderUpdateFence;
    private static final MethodHandle MTLRenderCommandEncoderWaitForFence;
    private static final MethodHandle MTLBlitCommandEncoderUpdateFence;
    private static final MethodHandle MTLBlitCommandEncoderWaitForFence;
    private static final MethodHandle initPipelines;
    private static final MethodHandle preheatTemporalDynamicWorkspace;
    private static final MethodHandle releaseDeviceCaches;


    private static final class ReflectionHiZ {
        private static final AddressLayout ADDRESS = ValueLayout.ADDRESS;
        private static final MethodHandle CREATE = downcallWithoutCritical(LAB_LOOKUP, "metallum_reflection_hiz_create_v2",
                FunctionDescriptor.of(ADDRESS, ADDRESS, INT, INT, INT, INT));
        private static final MethodHandle OUTPUT = downcall(LAB_LOOKUP, "metallum_reflection_hiz_output_v1",
                FunctionDescriptor.of(ADDRESS, ADDRESS));
        private static final MethodHandle PYRAMID = downcall(LAB_LOOKUP, "metallum_reflection_hiz_pyramid_v1",
                FunctionDescriptor.of(ADDRESS, ADDRESS));
        private static final MethodHandle ENCODE = downcallWithoutCritical(LAB_LOOKUP, "metallum_reflection_hiz_encode_v7",
                FunctionDescriptor.of(INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, INT, INT, INT,
                        ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS,
                        ADDRESS, INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, LONG, ADDRESS));
    }

    public static MemorySegment metallum_reflection_hiz_create_v2(MemorySegment device, int width, int height,
            int receiverWidth, int receiverHeight) {
        try {
            return (MemorySegment) ReflectionHiZ.CREATE.invokeExact(device, width, height, receiverWidth, receiverHeight);
        } catch (Throwable failure) {
            throw bridgeFailure("metallum_reflection_hiz_create_v2", failure);
        }
    }

    public static MemorySegment metallum_reflection_hiz_output_v1(MemorySegment workspace) {
        try {
            return (MemorySegment) ReflectionHiZ.OUTPUT.invokeExact(workspace);
        } catch (Throwable failure) {
            throw bridgeFailure("metallum_reflection_hiz_output_v1", failure);
        }
    }

    public static MemorySegment metallum_reflection_hiz_pyramid_v1(MemorySegment workspace) {
        try {
            return (MemorySegment) ReflectionHiZ.PYRAMID.invokeExact(workspace);
        } catch (Throwable failure) {
            throw bridgeFailure("metallum_reflection_hiz_pyramid_v1", failure);
        }
    }

    public static int metallum_reflection_hiz_encode_v7(
            MemorySegment workspace, MemorySegment commandBuffer, MemorySegment receiver,
            MemorySegment color, MemorySegment depth, MemorySegment fence, MemorySegment view,
            int viewBytes, int detailed, int receiverFlags, MemorySegment directory, MemorySegment arena,
            MemorySegment blocks, MemorySegment chests, MemorySegment models,
            MemorySegment modelTextures, MemorySegment modelSampler, MemorySegment environment,
            int environmentOffset, MemorySegment shadow0, MemorySegment shadow1, MemorySegment shadow2,
            MemorySegment shadowSampler, MemorySegment lodDepth, MemorySegment lodProjection, long lodOffset, MemorySegment lodFog) {
        try {
            return (int) ReflectionHiZ.ENCODE.invokeExact(workspace, commandBuffer, receiver, color,
                    depth, fence, view, viewBytes, detailed, receiverFlags, directory, arena, blocks, chests,
                    models, modelTextures, modelSampler, environment, environmentOffset,
                    shadow0, shadow1, shadow2, shadowSampler, lodDepth, lodProjection, lodOffset, lodFog);
        } catch (Throwable failure) {
            throw bridgeFailure("metallum_reflection_hiz_encode_v7", failure);
        }
    }

    /** Optional additive lab ABI only; default initialization never requires these symbols. */
    public static MemorySegment optionalMetalDeltaLabSymbol(final String name) {
        if (!name.startsWith("metallum_metal_delta_lab_")) {
            throw new IllegalArgumentException("restricted lab symbol namespace");
        }
        return LAB_LOOKUP.find(name).orElse(MemorySegment.NULL);
    }

    public static MethodHandle bindSparseSolidSymbol(final String symbol, final FunctionDescriptor descriptor) {
        if (!symbol.startsWith("metallum_sparse_solid_")) {
            throw new IllegalArgumentException("Unexpected sparse SOLID symbol");
        }
        return downcallWithoutCritical(LAB_LOOKUP, symbol, descriptor);
    }

    private static MethodHandle downcall(final SymbolLookup lookup, final String symbol, final FunctionDescriptor descriptor) {
        return LINKER.downcallHandle(lookup.findOrThrow(symbol), descriptor, Linker.Option.critical(false));
    }

    private static MethodHandle downcallWithoutCritical(final SymbolLookup lookup, final String symbol, final FunctionDescriptor descriptor) {
        return LINKER.downcallHandle(lookup.findOrThrow(symbol), descriptor);
    }

    private static MethodHandle optionalDowncallWithoutCritical(
            final SymbolLookup lookup, final String symbol, final FunctionDescriptor descriptor
    ) {
        MemorySegment address = lookup.find(symbol).orElse(null);
        return address == null ? null : LINKER.downcallHandle(address, descriptor);
    }

    public static MemorySegment metallum_create_system_default_device() {
        try {
            return (MemorySegment) createSystemDefaultDevice.invokeExact();
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_create_system_default_device", throwable);
        }
    }

    public static void beginRenderWaitTiming() {
        if (renderWaitBegin == null || renderWaitEnd == null) return;
        try {
            renderWaitBegin.invokeExact();
        } catch (Throwable failure) {
            throw bridgeFailure("metallum_render_wait_begin_v1", failure);
        }
    }

    public static long endRenderWaitTiming() {
        if (renderWaitEnd == null) return -1L;
        try {
            return (long) renderWaitEnd.invokeExact();
        } catch (Throwable failure) {
            throw bridgeFailure("metallum_render_wait_end_v1", failure);
        }
    }

    public static String metallum_copy_device_name(final MemorySegment device) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment buffer = arena.allocate(256L);
            int result = (int) copyDeviceName.invokeExact(segment(device), buffer, 256L);
            return result == 0 ? buffer.getString(0L) : "";
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_copy_device_name", throwable);
        }
    }

    public static double metallum_NSWindow_backingScaleFactor(final MemorySegment window) {
        try {
            return (double) NSWindowBackingScaleFactor.invokeExact(segment(window));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_NSWindow_backingScaleFactor", throwable);
        }
    }

    public static MemorySegment metallum_create_edr_monitor(final MemorySegment window) {
        try {
            return (MemorySegment) createEdrMonitor.invokeExact(segment(window));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_create_edr_monitor", throwable);
        }
    }

    public static EdrCapabilities metallum_EDRMonitor_query(final MemorySegment monitor) {
        if (isNullHandle(monitor)) {
            return EdrCapabilities.SDR;
        }
        try {
            long packed = (long) EDRMonitorQuery.invokeExact(segment(monitor));
            return new EdrCapabilities(
                    Float.intBitsToFloat((int) packed),
                    Float.intBitsToFloat((int) (packed >>> 32))
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_EDRMonitor_query", throwable);
        }
    }

    public static long metallum_renderer_capabilities_v1(
            final MemorySegment device,
            final MemorySegment monitor
    ) {
        try {
            return (long) rendererCapabilitiesV1.invokeExact(segment(device), segment(monitor));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_renderer_capabilities_v1", throwable);
        }
    }

    public static MemorySegment metallum_create_metal_layer(final MemorySegment device, final double contentsScale) {
        try {
            return (MemorySegment) createMetalLayer.invokeExact(segment(device), contentsScale);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_create_metal_layer", throwable);
        }
    }

    public static MemorySegment metallum_fullscreen_create(final MemorySegment nsWindow, final MemorySegment metalLayer) {
        try {
            return (MemorySegment) fullscreenCreate.invokeExact(segment(nsWindow), segment(metalLayer));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_fullscreen_create", throwable);
        }
    }

    public static int metallum_fullscreen_set(final MemorySegment coordinator, final int enabled) {
        try {
            return (int) fullscreenSet.invokeExact(segment(coordinator), enabled);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_fullscreen_set", throwable);
        }
    }

    public static int metallum_fullscreen_toggle(final MemorySegment coordinator) {
        try {
            return (int) fullscreenToggle.invokeExact(segment(coordinator));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_fullscreen_toggle", throwable);
        }
    }

    public static long metallum_fullscreen_query(final MemorySegment coordinator) {
        try {
            return (long) fullscreenQuery.invokeExact(segment(coordinator));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_fullscreen_query", throwable);
        }
    }

    public static void metallum_fullscreen_release(final MemorySegment coordinator) {
        try {
            fullscreenRelease.invokeExact(segment(coordinator));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_fullscreen_release", throwable);
        }
    }

    public static void metallum_NSView_setMetalLayer(final MemorySegment view, final MemorySegment layer) {
        try {
            NSViewSetMetalLayer.invokeExact(segment(view), segment(layer));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_NSView_setMetalLayer", throwable);
        }
    }

    public static void metallum_NSView_clearLayer(final MemorySegment view) {
        try {
            NSViewClearLayer.invokeExact(segment(view));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_NSView_clearLayer", throwable);
        }
    }

    public static void metallum_set_debug_labels_enabled(final boolean enabled) {
        try {
            setDebugLabelsEnabled.invokeExact(enabled ? 1 : 0);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_set_debug_labels_enabled", throwable);
        }
    }

    /** Returns and clears the newest completed presented-frame GPU duration, or zero when unavailable. */
    public static double metallum_drs_consume_completed_frame_time_seconds() {
        try {
            return (double) consumeDrsCompletedFrameTimeSeconds.invokeExact();
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_drs_consume_completed_frame_time_seconds", throwable);
        }
    }

    public static void metallum_gpu_timing_set_benchmark_state(
            final int segmentIndex,
            final int phase,
            final String scalerMode
    ) {
        try (Arena arena = Arena.ofConfined()) {
            setGpuTimingBenchmarkState.invokeExact(segmentIndex, phase, toCString(arena, scalerMode));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gpu_timing_set_benchmark_state", throwable);
        }
    }

    public static int metallum_gpu_timing_closed_measurement_status_v1(
            final int segmentIndex, final long expectedFrames
    ) {
        try {
            return (int) closedMeasurementStatusV1.invokeExact(segmentIndex, expectedFrames);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gpu_timing_closed_measurement_status_v1", throwable);
        }
    }

    public static void metallum_gpu_timing_record_java_workload(
            final MemorySegment commandBuffer,
            final long cpuToSharedBytes,
            final long cpuToSharedOperations,
            final long cpuTransientRequestedBytes,
            final long cpuTransientReservedBytes,
            final long gpuTransientRequestedBytes,
            final long gpuTransientReservedBytes,
            final long cpuRenderSubmissionNanos
    ) {
        try {
            recordJavaWorkload.invokeExact(
                    segment(commandBuffer),
                    cpuToSharedBytes,
                    cpuToSharedOperations,
                    cpuTransientRequestedBytes,
                    cpuTransientReservedBytes,
                    gpuTransientRequestedBytes,
                    gpuTransientReservedBytes,
                    cpuRenderSubmissionNanos
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gpu_timing_record_java_workload", throwable);
        }
    }

    public static int metallum_validate_frame_graph_v1(final MemorySegment packet) {
        if (packet == null || packet.byteSize() == 0L) {
            throw new IllegalArgumentException("Frame graph ABI packet must not be empty");
        }
        try {
            return (int) validateFrameGraphV1.invokeExact(segment(packet), packet.byteSize());
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_validate_frame_graph_v1", throwable);
        }
    }

    public static int metallum_validate_frame_state_v4(final MemorySegment packet) {
        return invokeFrameState("metallum_validate_frame_state_v4", validateFrameStateV4, packet);
    }

    public static int metallum_set_frame_state_v4(final MemorySegment packet) {
        return invokeFrameState("metallum_set_frame_state_v4", setFrameStateV4, packet);
    }

    public static int publishFrameState(final MemorySegment packet, final boolean stableGeometry) {
        if (!stableGeometry || setGeometryPresentFrameStateV1 == null) {
            return metallum_set_frame_state_v4(packet);
        }
        return invokeFrameState("metallum_set_geometry_present_frame_state_v1", setGeometryPresentFrameStateV1, packet);
    }

    public static int metallum_lighting_batch_abi_version_v1() {
        try {
            return (int) lightingBatchAbiVersionV1.invokeExact();
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_lighting_batch_abi_version_v1", throwable);
        }
    }

    public static int metallum_lighting_layout_v1(final MemorySegment output) {
        if (output == null || output.byteSize() == 0L) {
            throw new IllegalArgumentException("Lighting layout packet must not be empty");
        }
        try {
            return (int) lightingLayoutV1.invokeExact(segment(output), output.byteSize());
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_lighting_layout_v1", throwable);
        }
    }

    public static MemorySegment metallum_lighting_create_context_v1(
            final MemorySegment device,
            final long generation,
            final int maxLights,
            final int indexCapacity,
            final int clustersX,
            final int clustersY,
            final int clustersZ
    ) {
        try {
            return (MemorySegment) lightingCreateContextV1.invokeExact(
                    segment(device),
                    generation,
                    maxLights,
                    indexCapacity,
                    clustersX,
                    clustersY,
                    clustersZ
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_lighting_create_context_v1", throwable);
        }
    }

    public static void metallum_lighting_release_context_v1(final MemorySegment context) {
        try {
            lightingReleaseContextV1.invokeExact(segment(context));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_lighting_release_context_v1", throwable);
        }
    }

    public static MemorySegment metallum_lighting_context_buffer_v1(
            final MemorySegment context,
            final int kind
    ) {
        try {
            return (MemorySegment) lightingContextBufferV1.invokeExact(segment(context), kind);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_lighting_context_buffer_v1", throwable);
        }
    }

    public static long metallum_lighting_context_buffer_bytes_v1(
            final MemorySegment context,
            final int kind
    ) {
        try {
            return (long) lightingContextBufferBytesV1.invokeExact(segment(context), kind);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_lighting_context_buffer_bytes_v1", throwable);
        }
    }

    public static int metallum_lighting_upload_and_build_v1(
            final MemorySegment context,
            final MemorySegment commandBuffer,
            final MemorySegment packet
    ) {
        if (packet == null || packet.byteSize() == 0L) {
            throw new IllegalArgumentException("Lighting upload packet must not be empty");
        }
        try {
            return (int) lightingUploadAndBuildV1.invokeExact(
                    segment(context),
                    segment(commandBuffer),
                    segment(packet),
                    packet.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_lighting_upload_and_build_v1", throwable);
        }
    }

    public static int metallum_lighting_last_completed_stats_v1(
            final MemorySegment context,
            final MemorySegment output
    ) {
        if (output == null || output.byteSize() == 0L) {
            throw new IllegalArgumentException("Lighting statistics packet must not be empty");
        }
        try {
            return (int) lightingLastCompletedStatsV1.invokeExact(
                    segment(context),
                    segment(output),
                    output.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_lighting_last_completed_stats_v1", throwable);
        }
    }

    public static int metallum_voxel_abi_version_v1() {
        try {
            return (int) voxelAbiVersionV1.invokeExact();
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_voxel_abi_version_v1", throwable);
        }
    }

    public static int metallum_voxel_layout_v1(final MemorySegment output) {
        if (output == null || output.byteSize() == 0L) {
            throw new IllegalArgumentException("Voxel layout packet must not be empty");
        }
        try {
            return (int) voxelLayoutV1.invokeExact(segment(output), output.byteSize());
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_voxel_layout_v1", throwable);
        }
    }

    public static MemorySegment metallum_voxel_create_context_v1(
            final MemorySegment device,
            final long lightingGeneration,
            final long clipmapGeneration,
            final long worldGeneration,
            final MemorySegment layouts,
            final int levelCount,
            final int maxPatchCount,
            final long stagingBytes
    ) {
        if (layouts == null || layouts.byteSize() == 0L) {
            throw new IllegalArgumentException("Voxel level layouts must not be empty");
        }
        try {
            return (MemorySegment) voxelCreateContextV1.invokeExact(
                    segment(device),
                    lightingGeneration,
                    clipmapGeneration,
                    worldGeneration,
                    segment(layouts),
                    layouts.byteSize(),
                    levelCount,
                    maxPatchCount,
                    stagingBytes
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_voxel_create_context_v1", throwable);
        }
    }

    public static void metallum_voxel_release_context_v1(final MemorySegment context) {
        try {
            voxelReleaseContextV1.invokeExact(segment(context));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_voxel_release_context_v1", throwable);
        }
    }

    public static MemorySegment metallum_voxel_context_buffer_v1(
            final MemorySegment context,
            final int kind,
            final int index
    ) {
        try {
            return (MemorySegment) voxelContextBufferV1.invokeExact(
                    segment(context), kind, index
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_voxel_context_buffer_v1", throwable);
        }
    }

    public static long metallum_voxel_context_buffer_bytes_v1(
            final MemorySegment context,
            final int kind,
            final int index
    ) {
        try {
            return (long) voxelContextBufferBytesV1.invokeExact(
                    segment(context), kind, index
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_voxel_context_buffer_bytes_v1", throwable);
        }
    }

    public static int metallum_voxel_upload_apply_v1(
            final MemorySegment context,
            final MemorySegment commandBuffer,
            final MemorySegment packet
    ) {
        if (packet == null || packet.byteSize() == 0L) {
            throw new IllegalArgumentException("Voxel upload packet must not be empty");
        }
        try {
            return (int) voxelUploadApplyV1.invokeExact(
                    segment(context), segment(commandBuffer), segment(packet), packet.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_voxel_upload_apply_v1", throwable);
        }
    }

    public static int metallum_voxel_last_completed_stats_v1(
            final MemorySegment context,
            final MemorySegment output
    ) {
        if (output == null || output.byteSize() == 0L) {
            throw new IllegalArgumentException("Voxel statistics packet must not be empty");
        }
        try {
            return (int) voxelLastCompletedStatsV1.invokeExact(
                    segment(context), segment(output), output.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_voxel_last_completed_stats_v1", throwable);
        }
    }

    public static int metallum_voxel_debug_checksum_v1(
            final MemorySegment context,
            final MemorySegment commandBuffer,
            final int level,
            final int slot
    ) {
        try {
            return (int) voxelDebugChecksumV1.invokeExact(
                    segment(context), segment(commandBuffer), level, slot
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_voxel_debug_checksum_v1", throwable);
        }
    }

    public static int metallum_voxel_debug_readback_v1(
            final MemorySegment context,
            final MemorySegment output
    ) {
        if (output == null || output.byteSize() == 0L) {
            throw new IllegalArgumentException("Voxel debug readback packet must not be empty");
        }
        try {
            return (int) voxelDebugReadbackV1.invokeExact(
                    segment(context), segment(output), output.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_voxel_debug_readback_v1", throwable);
        }
    }

    public static int metallum_dynamic_shadow_abi_version_v1() {
        try {
            return (int) dynamicShadowAbiVersionV1.invokeExact();
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_dynamic_shadow_abi_version_v1", throwable);
        }
    }

    public static int metallum_dynamic_shadow_layout_v1(final MemorySegment output) {
        if (output == null || output.byteSize() != 32L) {
            throw new IllegalArgumentException("Dynamic shadow layout packet must be 32 bytes");
        }
        try {
            return (int) dynamicShadowLayoutV1.invokeExact(segment(output), output.byteSize());
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_dynamic_shadow_layout_v1", throwable);
        }
    }

    public static MemorySegment metallum_dynamic_shadow_create_context_v1(
            final MemorySegment device,
            final long atlasSuffixOffset,
            final long atlasSuffixBytes
    ) {
        try {
            return (MemorySegment) dynamicShadowCreateContextV1.invokeExact(
                    segment(device), atlasSuffixOffset, atlasSuffixBytes
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_dynamic_shadow_create_context_v1", throwable);
        }
    }

    public static void metallum_dynamic_shadow_release_context_v1(final MemorySegment context) {
        try {
            dynamicShadowReleaseContextV1.invokeExact(segment(context));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_dynamic_shadow_release_context_v1", throwable);
        }
    }

    public static int metallum_dynamic_shadow_encode_v1(
            final MemorySegment dynamicContext,
            final MemorySegment voxelContext,
            final MemorySegment commandBuffer,
            final MemorySegment atlas,
            final MemorySegment globalFence,
            final MemorySegment packet
    ) {
        if (packet == null || packet.byteSize() == 0L) {
            throw new IllegalArgumentException("Dynamic shadow packet must not be empty");
        }
        try {
            return (int) dynamicShadowEncodeV1.invokeExact(
                    segment(dynamicContext), segment(voxelContext), segment(commandBuffer),
                    segment(atlas), segment(globalFence), segment(packet), packet.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_dynamic_shadow_encode_v1", throwable);
        }
    }

    public static int metallum_dynamic_shadow_upload_shapes_v1(
            final MemorySegment dynamicContext,
            final MemorySegment table,
            final MemorySegment level0,
            final MemorySegment level1,
            final MemorySegment level2
    ) {
        try {
            return (int) dynamicShadowUploadShapesV1.invokeExact(
                    segment(dynamicContext),
                    segment(table), table == null ? 0L : table.byteSize(),
                    segment(level0), level0 == null ? 0L : level0.byteSize(),
                    segment(level1), level1 == null ? 0L : level1.byteSize(),
                    segment(level2), level2 == null ? 0L : level2.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_dynamic_shadow_upload_shapes_v1", throwable);
        }
    }

    public static int metallum_gi_field_abi_version_v1() {
        try {
            return (int) giFieldAbiVersionV1.invokeExact();
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_field_abi_version_v1", throwable);
        }
    }

    public static int metallum_gi_field_layout_v1(
            final MemorySegment destination,
            final long destinationBytes
    ) {
        try {
            return (int) giFieldLayoutV1.invokeExact(segment(destination), destinationBytes);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_field_layout_v1", throwable);
        }
    }

    public static MemorySegment metallum_gi_field_create_context_v1(
            final MemorySegment device,
            final MemorySegment queue,
            final long worldGeneration
    ) {
        try {
            return (MemorySegment) giFieldCreateContextV1.invokeExact(
                    segment(device), segment(queue), worldGeneration
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_field_create_context_v1", throwable);
        }
    }

    public static int metallum_gi_field_upload_once_v1(
            final MemorySegment context,
            final long worldGeneration,
            final MemorySegment origins,
            final long originsBytes,
            final MemorySegment field,
            final long fieldBytes,
            final MemorySegment coverage,
            final long coverageBytes
    ) {
        try {
            return (int) giFieldUploadOnceV1.invokeExact(
                    segment(context),
                    worldGeneration,
                    segment(origins),
                    originsBytes,
                    segment(field),
                    fieldBytes,
                    segment(coverage),
                    coverageBytes
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_field_upload_once_v1", throwable);
        }
    }

    public static int metallum_gi_field_await_ready_v1(
            final MemorySegment context,
            final long timeoutMilliseconds
    ) {
        try {
            return (int) giFieldAwaitReadyV1.invokeExact(segment(context), timeoutMilliseconds);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_field_await_ready_v1", throwable);
        }
    }

    public static int metallum_gi_field_reset_v1(
            final MemorySegment context,
            final long worldGeneration
    ) {
        try {
            return (int) giFieldResetV1.invokeExact(segment(context), worldGeneration);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_field_reset_v1", throwable);
        }
    }

    public static int metallum_gi_field_capture_mip_once_v1(
            final MemorySegment context,
            final int cascade,
            final int mip,
            final MemorySegment outField,
            final long fieldBytes,
            final MemorySegment outCoverage,
            final long coverageBytes
    ) {
        try {
            return (int) giFieldCaptureMipOnceV1.invokeExact(
                    segment(context), cascade, mip,
                    segment(outField), fieldBytes,
                    segment(outCoverage), coverageBytes
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_field_capture_mip_once_v1", throwable);
        }
    }

    public static int metallum_gi_field_get_stats_v1(
            final MemorySegment context,
            final MemorySegment destination,
            final long destinationBytes
    ) {
        try {
            return (int) giFieldGetStatsV1.invokeExact(
                    segment(context), segment(destination), destinationBytes
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_field_get_stats_v1", throwable);
        }
    }

    public static void metallum_gi_field_release_context_v1(final MemorySegment context) {
        try {
            giFieldReleaseContextV1.invokeExact(segment(context));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_field_release_context_v1", throwable);
        }
    }

    public static int metallum_gi_semantic_abi_version_v1() {
        try {
            return (int) giSemanticAbiVersionV1.invokeExact();
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_semantic_abi_version_v1", throwable);
        }
    }

    public static int metallum_gi_semantic_layout_v1(
            final MemorySegment destination,
            final long destinationBytes
    ) {
        try {
            return (int) giSemanticLayoutV1.invokeExact(segment(destination), destinationBytes);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_semantic_layout_v1", throwable);
        }
    }

    public static MemorySegment metallum_gi_semantic_create_context_v1(
            final MemorySegment device,
            final MemorySegment queue,
            final long worldGeneration
    ) {
        try {
            return (MemorySegment) giSemanticCreateContextV1.invokeExact(
                    segment(device), segment(queue), worldGeneration
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_semantic_create_context_v1", throwable);
        }
    }

    public static int metallum_gi_semantic_upload_once_v1(
            final MemorySegment context,
            final MemorySegment header,
            final MemorySegment material,
            final MemorySegment emission,
            final MemorySegment faces0,
            final MemorySegment faces1,
            final MemorySegment state,
            final MemorySegment palette,
            final MemorySegment coverage
    ) {
        try {
            return (int) giSemanticUploadOnceV1.invokeExact(
                    segment(context),
                    segment(header), header.byteSize(),
                    segment(material), material.byteSize(),
                    segment(emission), emission.byteSize(),
                    segment(faces0), faces0.byteSize(),
                    segment(faces1), faces1.byteSize(),
                    segment(state), state.byteSize(),
                    segment(palette), palette.byteSize(),
                    segment(coverage), coverage.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_semantic_upload_once_v1", throwable);
        }
    }

    public static int metallum_gi_semantic_await_ready_v1(
            final MemorySegment context,
            final long timeoutMilliseconds
    ) {
        try {
            return (int) giSemanticAwaitReadyV1.invokeExact(segment(context), timeoutMilliseconds);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_semantic_await_ready_v1", throwable);
        }
    }

    public static int metallum_gi_semantic_reset_v1(
            final MemorySegment context,
            final long worldGeneration,
            final long clipmapGeneration,
            final long paletteGeneration,
            final long contentGeneration
    ) {
        try {
            return (int) giSemanticResetV1.invokeExact(
                    segment(context), worldGeneration, clipmapGeneration, paletteGeneration, contentGeneration
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_semantic_reset_v1", throwable);
        }
    }

    public static int metallum_gi_semantic_capture_slice_once_v1(
            final MemorySegment context,
            final MemorySegment request,
            final MemorySegment info,
            final MemorySegment material,
            final MemorySegment emission,
            final MemorySegment faces0,
            final MemorySegment faces1,
            final MemorySegment state,
            final MemorySegment palette,
            final MemorySegment coverage
    ) {
        try {
            return (int) giSemanticCaptureSliceOnceV1.invokeExact(
                    segment(context),
                    segment(request), request.byteSize(),
                    segment(info), info.byteSize(),
                    segment(material), material.byteSize(),
                    segment(emission), emission.byteSize(),
                    segment(faces0), faces0.byteSize(),
                    segment(faces1), faces1.byteSize(),
                    segment(state), state.byteSize(),
                    segment(palette), palette.byteSize(),
                    segment(coverage), coverage.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_semantic_capture_slice_once_v1", throwable);
        }
    }

    public static int metallum_gi_semantic_get_stats_v1(
            final MemorySegment context,
            final MemorySegment destination,
            final long destinationBytes
    ) {
        try {
            return (int) giSemanticGetStatsV1.invokeExact(
                    segment(context), segment(destination), destinationBytes
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_semantic_get_stats_v1", throwable);
        }
    }

    public static void metallum_gi_semantic_release_context_v1(final MemorySegment context) {
        try {
            giSemanticReleaseContextV1.invokeExact(segment(context));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_semantic_release_context_v1", throwable);
        }
    }

    public static int metallum_gi_direct_source_abi_version_v1() {
        try {
            return (int) giDirectSourceAbiVersionV1.invokeExact();
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_direct_source_abi_version_v1", throwable);
        }
    }

    public static int metallum_gi_direct_source_layout_v1(
            final MemorySegment destination,
            final long destinationBytes
    ) {
        try {
            return (int) giDirectSourceLayoutV1.invokeExact(segment(destination), destinationBytes);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_direct_source_layout_v1", throwable);
        }
    }

    public static MemorySegment metallum_gi_direct_source_create_context_v1(
            final MemorySegment device,
            final MemorySegment queue,
            final long worldGeneration
    ) {
        try {
            return (MemorySegment) giDirectSourceCreateContextV1.invokeExact(
                    segment(device), segment(queue), worldGeneration
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_direct_source_create_context_v1", throwable);
        }
    }

    public static int metallum_gi_direct_source_encode_dirty_v1(
            final MemorySegment context,
            final MemorySegment commandBuffer,
            final MemorySegment fence,
            final MemorySegment header,
            final MemorySegment bricks,
            final MemorySegment cells,
            final MemorySegment sources
    ) {
        try {
            return (int) giDirectSourceEncodeDirtyV1.invokeExact(
                    segment(context), segment(commandBuffer), segment(fence),
                    segment(header), header.byteSize(), segment(bricks), bricks.byteSize(),
                    segment(cells), cells.byteSize(), segment(sources), sources.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_direct_source_encode_dirty_v1", throwable);
        }
    }

    public static int metallum_gi_direct_source_await_ready_v1(
            final MemorySegment context,
            final long timeoutMilliseconds
    ) {
        try {
            return (int) giDirectSourceAwaitReadyV1.invokeExact(segment(context), timeoutMilliseconds);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_direct_source_await_ready_v1", throwable);
        }
    }

    public static int metallum_gi_direct_source_relabel_v1(
            final MemorySegment context,
            final MemorySegment header
    ) {
        try {
            return (int) giDirectSourceRelabelV1.invokeExact(
                    segment(context), segment(header), header.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_direct_source_relabel_v1", throwable);
        }
    }

    public static int metallum_gi_direct_source_reset_v1(
            final MemorySegment context,
            final long worldGeneration,
            final long clipmapGeneration,
            final long paletteGeneration,
            final long contentGeneration,
            final long staticSourceEpoch,
            final long environmentEpoch
    ) {
        try {
            return (int) giDirectSourceResetV1.invokeExact(
                    segment(context), worldGeneration, clipmapGeneration, paletteGeneration,
                    contentGeneration, staticSourceEpoch, environmentEpoch
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_direct_source_reset_v1", throwable);
        }
    }

    public static int metallum_gi_direct_source_capture_slice_once_v1(
            final MemorySegment context,
            final int cascade,
            final int slice,
            final MemorySegment direct,
            final MemorySegment geometry
    ) {
        try {
            return (int) giDirectSourceCaptureSliceOnceV1.invokeExact(
                    segment(context), cascade, slice,
                    segment(direct), direct.byteSize(), segment(geometry), geometry.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_direct_source_capture_slice_once_v1", throwable);
        }
    }

    public static int metallum_gi_direct_debug_probe_abi_version_v1() {
        try {
            return (int) giDirectDebugProbeAbiVersionV1.invokeExact();
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_direct_debug_probe_abi_version_v1", throwable);
        }
    }

    public static int metallum_gi_direct_debug_probe_layout_v1(
            final MemorySegment destination,
            final long destinationBytes
    ) {
        requireDestinationBounds(destination, destinationBytes, "G3 debug probe layout");
        try {
            return (int) giDirectDebugProbeLayoutV1.invokeExact(
                    segment(destination), destinationBytes
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_direct_debug_probe_layout_v1", throwable);
        }
    }

    public static int metallum_gi_direct_begin_debug_probe_v1(
            final MemorySegment context,
            final MemorySegment request
    ) {
        try {
            return (int) giDirectBeginDebugProbeV1.invokeExact(
                    segment(context), segment(request), request.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_direct_begin_debug_probe_v1", throwable);
        }
    }

    public static int metallum_gi_direct_poll_debug_probe_v1(
            final MemorySegment context,
            final MemorySegment result
    ) {
        try {
            return (int) giDirectPollDebugProbeV1.invokeExact(
                    segment(context), segment(result), result.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_direct_poll_debug_probe_v1", throwable);
        }
    }

    public static int metallum_gi_direct_source_get_stats_v1(
            final MemorySegment context,
            final MemorySegment destination,
            final long destinationBytes
    ) {
        try {
            return (int) giDirectSourceGetStatsV1.invokeExact(
                    segment(context), segment(destination), destinationBytes
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_direct_source_get_stats_v1", throwable);
        }
    }

    public static int metallum_gi_direct_source_publish_scheduler_v1(
            final MemorySegment context,
            final long queued,
            final long completed,
            final long discarded,
            final long pending,
            final long fullVolumeRebuilds
    ) {
        try {
            return (int) giDirectSourcePublishSchedulerV1.invokeExact(
                    segment(context), queued, completed, discarded, pending, fullVolumeRebuilds
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_direct_source_publish_scheduler_v1", throwable);
        }
    }

    public static void metallum_gi_direct_source_release_context_v1(final MemorySegment context) {
        try {
            giDirectSourceReleaseContextV1.invokeExact(segment(context));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_direct_source_release_context_v1", throwable);
        }
    }

    public static int metallum_gi_transport_abi_version_v1() {
        try {
            return (int) giTransportAbiVersionV1.invokeExact();
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_transport_abi_version_v1", throwable);
        }
    }

    public static int metallum_gi_transport_layout_v1(
            final MemorySegment destination,
            final long destinationBytes
    ) {
        try {
            return (int) giTransportLayoutV1.invokeExact(segment(destination), destinationBytes);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_transport_layout_v1", throwable);
        }
    }

    public static MemorySegment metallum_gi_transport_create_context_v1(
            final MemorySegment device,
            final MemorySegment queue,
            final long worldGeneration
    ) {
        try {
            return (MemorySegment) giTransportCreateContextV1.invokeExact(
                    segment(device), segment(queue), worldGeneration
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_transport_create_context_v1", throwable);
        }
    }

    public static int metallum_gi_transport_attach_telemetry_v1(
            final MemorySegment context,
            final MemorySegment directContext
    ) {
        try {
            return (int) giTransportAttachTelemetryV1.invokeExact(
                    segment(context), segment(directContext)
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_transport_attach_telemetry_v1", throwable);
        }
    }

    public static int metallum_gi_transport_encode_frozen_v1(
            final MemorySegment context,
            final MemorySegment directContext,
            final MemorySegment commandBuffer,
            final MemorySegment fence,
            final MemorySegment header,
            final MemorySegment cells
    ) {
        try {
            return (int) giTransportEncodeFrozenV1.invokeExact(
                    segment(context), segment(directContext),
                    segment(commandBuffer), segment(fence),
                    segment(header), header.byteSize(),
                    segment(cells), cells.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_transport_encode_frozen_v1", throwable);
        }
    }

    public static int metallum_gi_transport_await_ready_v1(
            final MemorySegment context,
            final long timeoutMilliseconds
    ) {
        try {
            return (int) giTransportAwaitReadyV1.invokeExact(segment(context), timeoutMilliseconds);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_transport_await_ready_v1", throwable);
        }
    }

    public static int metallum_gi_transport_get_stats_v1(
            final MemorySegment context,
            final MemorySegment destination,
            final long destinationBytes
    ) {
        try {
            return (int) giTransportGetStatsV1.invokeExact(
                    segment(context), segment(destination), destinationBytes
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_transport_get_stats_v1", throwable);
        }
    }

    public static int metallum_gi_transport_report_stale_v1(final MemorySegment context) {
        try {
            return (int) giTransportReportStaleV1.invokeExact(segment(context));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_transport_report_stale_v1", throwable);
        }
    }

    public static int metallum_gi_transport_capture_volume_once_v1(
            final MemorySegment context,
            final MemorySegment bounce,
            final MemorySegment shR,
            final MemorySegment shG,
            final MemorySegment shB,
            final MemorySegment confidence
    ) {
        try {
            return (int) giTransportCaptureVolumeOnceV1.invokeExact(
                    segment(context),
                    segment(bounce), bounce.byteSize(),
                    segment(shR), shR.byteSize(),
                    segment(shG), shG.byteSize(),
                    segment(shB), shB.byteSize(),
                    segment(confidence), confidence.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_transport_capture_volume_once_v1", throwable);
        }
    }

    public static int metallum_gi_transport_begin_debug_capture_v1(
            final MemorySegment context
    ) {
        try {
            return (int) giTransportBeginDebugCaptureV1.invokeExact(segment(context));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_transport_begin_debug_capture_v1", throwable);
        }
    }

    public static int metallum_gi_transport_poll_debug_capture_v1(
            final MemorySegment context,
            final MemorySegment bounce,
            final MemorySegment shR,
            final MemorySegment shG,
            final MemorySegment shB,
            final MemorySegment confidence
    ) {
        try {
            return (int) giTransportPollDebugCaptureV1.invokeExact(
                    segment(context),
                    segment(bounce), bounce.byteSize(),
                    segment(shR), shR.byteSize(),
                    segment(shG), shG.byteSize(),
                    segment(shB), shB.byteSize(),
                    segment(confidence), confidence.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_transport_poll_debug_capture_v1", throwable);
        }
    }

    public static void metallum_gi_transport_release_context_v1(final MemorySegment context) {
        try {
            giTransportReleaseContextV1.invokeExact(segment(context));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_transport_release_context_v1", throwable);
        }
    }

    public static int metallum_gi_live_abi_version_v1() {
        try {
            return (int) giLiveAbiVersionV1.invokeExact();
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_live_abi_version_v1", throwable);
        }
    }

    public static int metallum_gi_live_debug_probe_abi_version_v1() {
        try {
            return (int) giLiveDebugProbeAbiVersionV1.invokeExact();
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_live_debug_probe_abi_version_v1", throwable);
        }
    }

    public static int metallum_gi_live_debug_probe_layout_v1(
            final MemorySegment destination,
            final long destinationBytes
    ) {
        requireDestinationBounds(destination, destinationBytes, "G6 debug probe layout");
        try {
            return (int) giLiveDebugProbeLayoutV1.invokeExact(
                    segment(destination), destinationBytes
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_live_debug_probe_layout_v1", throwable);
        }
    }

    public static int metallum_gi_live_layout_v1(
            final MemorySegment destination,
            final long destinationBytes
    ) {
        requireDestinationBounds(destination, destinationBytes, "G6 live layout");
        try {
            return (int) giLiveLayoutV1.invokeExact(segment(destination), destinationBytes);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_live_layout_v1", throwable);
        }
    }

    public static MemorySegment metallum_gi_live_create_context_v1(
            final MemorySegment device,
            final MemorySegment queue,
            final MemorySegment directContext,
            final long worldGeneration
    ) {
        try {
            return (MemorySegment) giLiveCreateContextV1.invokeExact(
                    segment(device), segment(queue), segment(directContext), worldGeneration
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_live_create_context_v1", throwable);
        }
    }

    public static int metallum_gi_live_invalidate_v1(
            final MemorySegment context,
            final MemorySegment header
    ) {
        try {
            return (int) giLiveInvalidateV1.invokeExact(
                    segment(context), segment(header), header.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_live_invalidate_v1", throwable);
        }
    }

    public static int metallum_gi_live_discard_receiver_history_v1(
            final MemorySegment context, final int cascade, final long mask
    ) {
        try {
            return (int) giLiveDiscardReceiverHistoryV1.invokeExact(context, cascade, mask);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_live_discard_receiver_history_v1", throwable);
        }
    }

    public static int metallum_gi_live_encode_cascade_v1(
            final MemorySegment context,
            final MemorySegment commandBuffer,
            final MemorySegment fence,
            final int inFlightSlot,
            final MemorySegment header,
            final MemorySegment cells
    ) {
        try {
            return (int) giLiveEncodeCascadeV1.invokeExact(
                    segment(context), segment(commandBuffer), segment(fence), inFlightSlot,
                    segment(header), header.byteSize(), segment(cells), cells.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_live_encode_cascade_v1", throwable);
        }
    }

    public static int metallum_gi_live_begin_debug_probe_v1(
            final MemorySegment context,
            final MemorySegment request
    ) {
        try {
            return (int) giLiveBeginDebugProbeV1.invokeExact(
                    segment(context), segment(request), request.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_live_begin_debug_probe_v1", throwable);
        }
    }

    public static int metallum_gi_live_poll_debug_probe_v1(
            final MemorySegment context,
            final MemorySegment result
    ) {
        try {
            return (int) giLivePollDebugProbeV1.invokeExact(
                    segment(context), segment(result), result.byteSize()
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_live_poll_debug_probe_v1", throwable);
        }
    }

    public static int metallum_gi_live_bind_vertex_v1(
            final MemorySegment context,
            final MemorySegment encoder,
            final int inFlightSlot,
            final boolean carrierSafe,
            final long suppressedNear,
            final long suppressedMiddle,
            final long suppressedFar
    ) {
        try {
            return (int) giLiveBindVertexV1.invokeExact(
                    segment(context), segment(encoder), inFlightSlot, carrierSafe ? 1 : 0,
                    suppressedNear, suppressedMiddle, suppressedFar
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_live_bind_vertex_v1", throwable);
        }
    }

    public static int metallum_gi_live_get_stats_v1(
            final MemorySegment context,
            final MemorySegment destination,
            final long destinationBytes
    ) {
        requireDestinationBounds(destination, destinationBytes, "G6 live stats");
        try {
            return (int) giLiveGetStatsV1.invokeExact(
                    segment(context), segment(destination), destinationBytes
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_live_get_stats_v1", throwable);
        }
    }

    public static void metallum_gi_live_release_context_v1(final MemorySegment context) {
        try {
            giLiveReleaseContextV1.invokeExact(segment(context));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_live_release_context_v1", throwable);
        }
    }

    public static int metallum_gi_receiver_abi_version_v1() {
        try {
            return (int) giReceiverAbiVersionV1.invokeExact();
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_receiver_abi_version_v1", throwable);
        }
    }

    public static int metallum_gi_receiver_layout_v1(
            final MemorySegment destination,
            final long destinationBytes
    ) {
        try {
            return (int) giReceiverLayoutV1.invokeExact(
                    segment(destination), destinationBytes
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_receiver_layout_v1", throwable);
        }
    }

    public static MemorySegment metallum_gi_receiver_create_context_v1(
            final MemorySegment transportContext
    ) {
        try {
            return (MemorySegment) giReceiverCreateContextV1.invokeExact(
                    segment(transportContext)
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_receiver_create_context_v1", throwable);
        }
    }

    public static int metallum_gi_receiver_bind_vertex_v1(
            final MemorySegment context,
            final MemorySegment encoder,
            final int arm,
            final int carrierSafe
    ) {
        try {
            return (int) giReceiverBindVertexV1.invokeExact(
                    segment(context), segment(encoder), arm, carrierSafe
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_receiver_bind_vertex_v1", throwable);
        }
    }

    public static int metallum_gi_receiver_get_stats_v1(
            final MemorySegment context,
            final MemorySegment destination,
            final long destinationBytes
    ) {
        try {
            return (int) giReceiverGetStatsV1.invokeExact(
                    segment(context), segment(destination), destinationBytes
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_receiver_get_stats_v1", throwable);
        }
    }

    public static void metallum_gi_receiver_release_context_v1(
            final MemorySegment context
    ) {
        try {
            giReceiverReleaseContextV1.invokeExact(segment(context));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_receiver_release_context_v1", throwable);
        }
    }

    public static MemorySegment metallum_radiance_context_create(
            final MemorySegment device,
            final MemorySegment queue,
            final long worldGen
    ) {
        try {
            return (MemorySegment) radianceContextCreate.invokeExact(segment(device), segment(queue), worldGen);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_radiance_context_create", throwable);
        }
    }

    public static boolean metallum_radiance_context_upload_source_frozen(
            final MemorySegment context,
            final long worldGen,
            final int originX,
            final int originY,
            final int originZ,
            final MemorySegment rgbaPtr,
            final MemorySegment validityPtr,
            final float strength,
            final float roughness,
            final boolean contributionOnly
    ) {
        try {
            int result = (int) radianceContextUploadSourceFrozen.invokeExact(
                    segment(context), worldGen, originX, originY, originZ,
                    segment(rgbaPtr), segment(validityPtr), strength, roughness,
                    contributionOnly ? 1 : 0);
            return result == 1;
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_radiance_context_upload_source_frozen", throwable);
        }
    }

    /**
     * Dedicated raw-handle binding path for the reflection context.  The context owns every
     * Metal resource, so Java never receives retainable texture or buffer pointers.
     */
    public static boolean metallum_radiance_context_bind_vertex_resources(
            final MemorySegment context,
            final MemorySegment encoder,
            final boolean contributionAllowed
    ) {
        try {
            int result = (int) radianceContextBindVertexResources.invokeExact(
                    segment(context), segment(encoder), contributionAllowed ? 1 : 0
            );
            return result == 1;
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_radiance_context_bind_vertex_resources", throwable);
        }
    }

    public static boolean metallum_radiance_context_get_stats(
            final MemorySegment context,
            final MemorySegment outStats
    ) {
        try {
            int result = (int) radianceContextGetStats.invokeExact(segment(context), segment(outStats));
            return result == 1;
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_radiance_context_get_stats", throwable);
        }
    }

    public static int metallum_radiance_context_build_status(final MemorySegment context) {
        try {
            return (int) radianceContextBuildStatus.invokeExact(segment(context));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_radiance_context_build_status", throwable);
        }
    }

    public static void metallum_radiance_context_destroy(final MemorySegment context) {
        try {
            radianceContextDestroy.invokeExact(segment(context));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_radiance_context_destroy", throwable);
        }
    }

    public static int metallum_encode_temporal_diagnostics_v3(
            final MemorySegment commandBuffer,
            final MemorySegment depthTexture,
            final MemorySegment motionTexture,
            final MemorySegment reactiveTexture,
            final MemorySegment classificationTexture,
            final int preserveMaterialReactive,
            final MemorySegment globalFence,
            final MemorySegment lodDepth,
            final MemorySegment lodProjection,
            final long lodOffset
    ) {
        try {
            return (int) encodeTemporalDiagnosticsV3.invokeExact(
                    segment(commandBuffer),
                    segment(depthTexture),
                    segment(motionTexture),
                    segment(reactiveTexture),
                    segment(classificationTexture),
                    preserveMaterialReactive,
                    segment(globalFence),
                    segment(lodDepth),
                    segment(lodProjection),
                    lodOffset
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_encode_temporal_diagnostics_v3", throwable);
        }
    }

    public static int metallum_commit_entity_velocity_replay(
            final MemorySegment commandBuffer,
            final MemorySegment depthTexture,
            final MemorySegment motionTexture,
            final MemorySegment reactiveTexture,
            final MemorySegment classificationTexture,
            final MemorySegment packetsBuffer,
            final int packetCount
    ) {
        try {
            return (int) commitEntityVelocityReplay.invokeExact(
                    segment(commandBuffer),
                    segment(depthTexture),
                    segment(motionTexture),
                    segment(reactiveTexture),
                    segment(classificationTexture),
                    segment(packetsBuffer),
                    packetCount
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_commit_entity_velocity_replay", throwable);
        }
    }

    private static int invokeFrameState(
            final String symbol,
            final MethodHandle handle,
            final MemorySegment packet
    ) {
        if (packet == null || packet.byteSize() == 0L) {
            throw new IllegalArgumentException("FrameState ABI packet must not be empty");
        }
        try {
            return (int) handle.invokeExact(segment(packet), packet.byteSize());
        } catch (Throwable throwable) {
            throw bridgeFailure(symbol, throwable);
        }
    }

    public static int metallum_init_pipelines(final MemorySegment device) {
        try {
            return (int) initPipelines.invokeExact(segment(device));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_init_pipelines", throwable);
        }
    }

    /**
     * Creates the display-sized Dynamic-Temporal inputs before policy admission
     * so the later Native -> Temporal transition has no cold MetalFX work.
     */
    public static int metallum_preheat_temporal_dynamic_workspace_v2(
            final MemorySegment device,
            final int sourcePixelFormat,
            final int displayWidth,
            final int displayHeight,
            final MemorySegment reservedLayer
    ) {
        try {
            return (int) preheatTemporalDynamicWorkspace.invokeExact(
                    segment(device), sourcePixelFormat, displayWidth, displayHeight,
                    segment(reservedLayer)
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_preheat_temporal_dynamic_workspace_v2", throwable);
        }
    }

    public static void metallum_release_device_caches(final MemorySegment device) {
        try {
            releaseDeviceCaches.invokeExact(segment(device));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_release_device_caches", throwable);
        }
    }


    public static long MTLDevice_maxMemoryAllocationSize(final MemorySegment device) {
        try {
            return (long) MTLDeviceMaxMemoryAllocationSize.invokeExact(segment(device));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLDevice_maxMemoryAllocationSize", throwable);
        }
    }

    public static boolean MTLDevice_supports32BitFloatFiltering(final MemorySegment device) {
        try {
            return (int) MTLDeviceSupports32BitFloatFiltering.invokeExact(segment(device)) == 1;
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLDevice_supports32BitFloatFiltering", throwable);
        }
    }

    public static boolean MTLFXSpatialScaler_supportsDevice(final MemorySegment device) {
        try {
            return (int) MTLFXSpatialScalerSupportsDevice.invokeExact(segment(device)) == 1;
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLFXSpatialScaler_supportsDevice", throwable);
        }
    }

    public static MemorySegment MTLDevice_makeCommandQueue(final MemorySegment device, final MemorySegment layer) {
        try {
            return (MemorySegment) MTLDeviceMakeCommandQueue.invokeExact(segment(device), segment(layer));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLDevice_makeCommandQueue", throwable);
        }
    }

    public static MemorySegment MTLCommandQueue_makeCommandBuffer(final MemorySegment commandQueue, final String label) {
        try {
            if (label == null) {
                return (MemorySegment) MTLCommandQueueMakeCommandBuffer.invokeExact(
                        segment(commandQueue),
                        MemorySegment.NULL
                );
            }
            try (Arena arena = Arena.ofConfined()) {
                return (MemorySegment) MTLCommandQueueMakeCommandBuffer.invokeExact(
                        segment(commandQueue),
                        toCString(arena, label)
                );
            }
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLCommandQueue_makeCommandBuffer", throwable);
        }
    }

    public static void MTLCommandBuffer_commit(final MemorySegment commandBuffer) {
        try {
            MTLCommandBufferCommit.invokeExact(segment(commandBuffer));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLCommandBuffer_commit", throwable);
        }
    }

    public static MemorySegment metallum_create_semaphore() {
        try {
            return (MemorySegment) createSemaphore.invokeExact();
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_create_semaphore", throwable);
        }
    }

    public static void MTLCommandBuffer_commitWithSignal(final MemorySegment commandBuffer, final MemorySegment semaphore) {
        try {
            MTLCommandBufferCommitWithSignal.invokeExact(segment(commandBuffer), segment(semaphore));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLCommandBuffer_commitWithSignal", throwable);
        }
    }

    public static MemorySegment metallum_frame_interpolation_create_v1(
            final MemorySegment device,
            final MemorySegment layer,
            final int width,
            final int height,
            final long pixelFormat,
            final long rendererGeneration
    ) {
        try {
            return (MemorySegment) frameInterpolationCreateV1.invokeExact(
                    segment(device), segment(layer), width, height, pixelFormat, rendererGeneration
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_frame_interpolation_create_v1", throwable);
        }
    }

    public static MemorySegment metallum_frame_interpolation_create_v2(
            final MemorySegment device,
            final MemorySegment layer,
            final int renderWidth,
            final int renderHeight,
            final int displayWidth,
            final int displayHeight,
            final long pixelFormat,
            final long rendererGeneration
    ) {
        try {
            return (MemorySegment) frameInterpolationCreateV2.invokeExact(
                    segment(device),
                    segment(layer),
                    renderWidth,
                    renderHeight,
                    displayWidth,
                    displayHeight,
                    pixelFormat,
                    rendererGeneration
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_frame_interpolation_create_v2", throwable);
        }
    }

    public static MemorySegment metallum_frame_interpolation_create_v3(
            final MemorySegment device,
            final MemorySegment layer,
            final int renderWidth,
            final int renderHeight,
            final int displayWidth,
            final int displayHeight,
            final long pixelFormat,
            final long rendererGeneration,
            final int inputMode
    ) {
        try {
            return (MemorySegment) frameInterpolationCreateV3.invokeExact(
                    segment(device), segment(layer), renderWidth, renderHeight,
                    displayWidth, displayHeight, pixelFormat, rendererGeneration,
                    inputMode
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_frame_interpolation_create_v3", throwable);
        }
    }

    public static int metallum_frame_interpolation_prepare_v1(
            final MemorySegment context,
            final MemorySegment commandBuffer,
            final long rendererGeneration,
            final MemorySegment outTicket
    ) {
        try {
            return (int) frameInterpolationPrepareV1.invokeExact(
                    segment(context), segment(commandBuffer), rendererGeneration, segment(outTicket)
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_frame_interpolation_prepare_v1", throwable);
        }
    }

    public static int metallum_frame_interpolation_prepare_v2(
            final MemorySegment context,
            final MemorySegment commandBuffer,
            final long rendererGeneration,
            final MemorySegment sourceTexture,
            final MemorySegment sceneTexture,
            final MemorySegment sceneDepthTexture,
            final MemorySegment semanticTexture,
            final MemorySegment uiTexture,
            final MemorySegment globalFence,
            final int sourceFlags,
            final int outputMode,
            final int sourceEncoding,
            final int materialGenerationActive,
            final int diagnosticPattern,
            final float currentHeadroom,
            final float hdrStrength,
            final float bloomStrength,
            final MemorySegment outTicket
    ) {
        try {
            return (int) frameInterpolationPrepareV2.invokeExact(
                    segment(context),
                    segment(commandBuffer),
                    rendererGeneration,
                    segment(sourceTexture),
                    segment(sceneTexture),
                    segment(sceneDepthTexture),
                    segment(semanticTexture),
                    segment(uiTexture),
                    segment(globalFence),
                    sourceFlags,
                    outputMode,
                    sourceEncoding,
                    materialGenerationActive,
                    diagnosticPattern,
                    currentHeadroom,
                    hdrStrength,
                    bloomStrength,
                    segment(outTicket)
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_frame_interpolation_prepare_v2", throwable);
        }
    }

    public static int metallum_frame_interpolation_publish_committed_v1(
            final MemorySegment context,
            final long ticket
    ) {
        try {
            return (int) frameInterpolationPublishCommittedV1.invokeExact(segment(context), ticket);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_frame_interpolation_publish_committed_v1", throwable);
        }
    }

    public static int metallum_frame_interpolation_cancel_v1(
            final MemorySegment context,
            final long ticket
    ) {
        try {
            return (int) frameInterpolationCancelV1.invokeExact(segment(context), ticket);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_frame_interpolation_cancel_v1", throwable);
        }
    }

    public static int metallum_frame_interpolation_drain_v1(
            final MemorySegment context,
            final long timeoutNanoseconds
    ) {
        try {
            return (int) frameInterpolationDrainV1.invokeExact(segment(context), timeoutNanoseconds);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_frame_interpolation_drain_v1", throwable);
        }
    }

    public static int metallum_frame_interpolation_release_v1(
            final MemorySegment context,
            final long timeoutNanoseconds
    ) {
        try {
            return (int) frameInterpolationReleaseV1.invokeExact(segment(context), timeoutNanoseconds);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_frame_interpolation_release_v1", throwable);
        }
    }

    public static long metallum_frame_interpolation_presented_generated_count_v1() {
        try {
            return (long) frameInterpolationPresentedGeneratedCountV1.invokeExact();
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_frame_interpolation_presented_generated_count_v1", throwable);
        }
    }

    /** Returns a process-lifetime FI transport counter selected by the stable v1 ABI. */
    public static long metallum_frame_interpolation_telemetry_counter_v1(final int selector) {
        try {
            return (long) frameInterpolationTelemetryCounterV1.invokeExact(selector);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_frame_interpolation_telemetry_counter_v1", throwable);
        }
    }

    /** Starts a new fixed-size on-glass interval percentile window. */
    public static void metallum_frame_interpolation_timed_interval_percentiles_reset_v1() {
        try {
            frameInterpolationTimedIntervalPercentilesResetV1.invokeExact();
        } catch (Throwable throwable) {
            throw bridgeFailure(
                    "metallum_frame_interpolation_timed_interval_percentiles_reset_v1", throwable
            );
        }
    }

    /** Returns a nearest-rank on-glass interval percentile in nanoseconds. */
    public static long metallum_frame_interpolation_timed_interval_percentile_v1(
            final int percentile
    ) {
        try {
            return (long) frameInterpolationTimedIntervalPercentileV1.invokeExact(percentile);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_frame_interpolation_timed_interval_percentile_v1", throwable);
        }
    }

    /** Returns a source-ready-to-real-on-glass latency percentile in nanoseconds. */
    public static long metallum_frame_interpolation_source_present_latency_percentile_v1(
            final int percentile
    ) {
        try {
            return (long) frameInterpolationSourcePresentLatencyPercentileV1.invokeExact(percentile);
        } catch (Throwable throwable) {
            throw bridgeFailure(
                    "metallum_frame_interpolation_source_present_latency_percentile_v1", throwable
            );
        }
    }

    /** Updates the reused native snapshot buffer in one FFI call. */
    public static synchronized int metallum_frame_interpolation_adaptive_snapshot_v1() {
        try {
            return (int) frameInterpolationAdaptiveSnapshotV1.invokeExact(
                    FRAME_INTERPOLATION_ADAPTIVE_SNAPSHOT_BUFFER
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_frame_interpolation_adaptive_snapshot_v1", throwable);
        }
    }

    /** Reads one field from the last adaptive snapshot without allocating. */
    public static long metallum_frame_interpolation_adaptive_snapshot_field_v1(final int field) {
        if (field < 0 || field >= FRAME_INTERPOLATION_ADAPTIVE_SNAPSHOT_FIELDS) {
            throw new IllegalArgumentException("unknown adaptive FI snapshot field " + field);
        }
        return FRAME_INTERPOLATION_ADAPTIVE_SNAPSHOT_BUFFER.get(LONG, (long) field * LONG.byteSize());
    }

    /** Returns the packed state/reason for one live FI coordinator generation. */
    public static long metallum_frame_interpolation_runtime_status_v1(
            final MemorySegment context
    ) {
        try {
            return (long) frameInterpolationRuntimeStatusV1.invokeExact(segment(context));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_frame_interpolation_runtime_status_v1", throwable);
        }
    }

    public static int metallum_frame_interpolation_manual_source_rate_v1(
            final MemorySegment layer, final int outputTarget, final int userLimit,
            final boolean allowSteadyThirty
    ) {
        if (frameInterpolationManualSourceRateV1 == null) return 0;
        try {
            return (int) frameInterpolationManualSourceRateV1.invokeExact(
                    segment(layer), outputTarget, userLimit, allowSteadyThirty ? 1 : 0);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_frame_interpolation_manual_source_rate_v1", throwable);
        }
    }

    public static int metallum_semaphore_wait(final MemorySegment semaphore, final long timeoutMs) {
        try {
            return (int) semaphoreWait.invokeExact(segment(semaphore), timeoutMs);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_semaphore_wait", throwable);
        }
    }

    public static int MTLCommandBuffer_isCompleted(final MemorySegment commandBuffer) {
        try {
            return (int) MTLCommandBufferIsCompleted.invokeExact(segment(commandBuffer));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLCommandBuffer_isCompleted", throwable);
        }
    }

    public static int MTLCommandBuffer_waitUntilCompleted(final MemorySegment commandBuffer, final long timeoutMs) {
        try {
            return (int) MTLCommandBufferWaitUntilCompleted.invokeExact(segment(commandBuffer), timeoutMs);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLCommandBuffer_waitUntilCompleted", throwable);
        }
    }

    public static void MTLCommandBuffer_pushDebugGroup(final MemorySegment commandBuffer, final String label) {
        try (Arena arena = Arena.ofConfined()) {
            MTLCommandBufferPushDebugGroup.invokeExact(segment(commandBuffer), toCString(arena, label));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLCommandBuffer_pushDebugGroup", throwable);
        }
    }

    public static void MTLCommandBuffer_popDebugGroup(final MemorySegment commandBuffer) {
        try {
            MTLCommandBufferPopDebugGroup.invokeExact(segment(commandBuffer));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLCommandBuffer_popDebugGroup", throwable);
        }
    }

    public static int MTLCommandBuffer_encodeSodiumLightLegacyPatchBatch(
            final MemorySegment commandBuffer,
            final MemorySegment globalFence,
            final MemorySegment packet,
            final long commandCount
    ) {
        try {
            return (int) MTLCommandBufferEncodeSodiumLightLegacyPatchBatch.invokeExact(
                    segment(commandBuffer),
                    segment(globalFence),
                    segment(packet),
                    packet.byteSize(),
                    commandCount
            );
        } catch (Throwable throwable) {
            throw bridgeFailure(
                    "metallum_MTLCommandBuffer_encodeSodiumLightLegacyPatchBatch_v1",
                    throwable
            );
        }
    }

    public static MemorySegment MTLCommandBuffer_makeBlitCommandEncoder(final MemorySegment commandBuffer) {
        try {
            return (MemorySegment) MTLCommandBufferMakeBlitCommandEncoder.invokeExact(segment(commandBuffer));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLCommandBuffer_makeBlitCommandEncoder", throwable);
        }
    }

    public static MemorySegment MTLCommandBuffer_makeTimedBlitCommandEncoder_v1(
            final MemorySegment commandBuffer, final int gpuTimingStage
    ) {
        try {
            return (MemorySegment) MTLCommandBufferMakeTimedBlitCommandEncoderV1.invokeExact(
                    segment(commandBuffer), gpuTimingStage
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLCommandBuffer_makeTimedBlitCommandEncoder_v1", throwable);
        }
    }

    public static void MTLCommandEncoder_endEncoding(final MemorySegment encoder) {
        try {
            MTLCommandEncoderEndEncoding.invokeExact(segment(encoder));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLCommandEncoder_endEncoding", throwable);
        }
    }

    public static void MTLBlitCommandEncoder_copyFromBufferToBuffer(
            final MemorySegment blitEncoder,
            final MemorySegment sourceBuffer,
            final long sourceOffset,
            final MemorySegment destinationBuffer,
            final long destinationOffset,
            final long length
    ) {
        try {
            MTLBlitCommandEncoderCopyFromBufferToBuffer.invokeExact(
                    segment(blitEncoder),
                    segment(sourceBuffer),
                    sourceOffset,
                    segment(destinationBuffer),
                    destinationOffset,
                    length
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLBlitCommandEncoder_copyFromBufferToBuffer", throwable);
        }
    }

    public static void MTLBlitCommandEncoder_copyFromBufferToTexture(
            final MemorySegment blitEncoder,
            final MemorySegment sourceBuffer,
            final long sourceOffset,
            final MemorySegment texture,
            final long mipLevel,
            final long slice,
            final long x,
            final long y,
            final long width,
            final long height,
            final long bytesPerRow,
            final long bytesPerImage
    ) {
        try {
            MTLBlitCommandEncoderCopyFromBufferToTexture.invokeExact(
                    segment(blitEncoder),
                    segment(sourceBuffer),
                    sourceOffset,
                    segment(texture),
                    mipLevel,
                    slice,
                    x,
                    y,
                    width,
                    height,
                    bytesPerRow,
                    bytesPerImage
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLBlitCommandEncoder_copyFromBufferToTexture", throwable);
        }
    }

    public static void MTLBlitCommandEncoder_copyFromTextureToTexture(
            final MemorySegment blitEncoder,
            final MemorySegment sourceTexture,
            final MemorySegment destinationTexture,
            final long mipLevel,
            final long sourceSlice,
            final long sourceX,
            final long sourceY,
            final long destinationSlice,
            final long destX,
            final long destY,
            final long width,
            final long height
    ) {
        try {
            MTLBlitCommandEncoderCopyFromTextureToTexture.invokeExact(
                    segment(blitEncoder),
                    segment(sourceTexture),
                    segment(destinationTexture),
                    mipLevel,
                    sourceSlice,
                    sourceX,
                    sourceY,
                    destinationSlice,
                    destX,
                    destY,
                    width,
                    height
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLBlitCommandEncoder_copyFromTextureToTexture", throwable);
        }
    }

    public static void MTLBlitCommandEncoder_copyFromTextureToBuffer(
            final MemorySegment blitEncoder,
            final MemorySegment sourceTexture,
            final MemorySegment destinationBuffer,
            final long destinationOffset,
            final long mipLevel,
            final long slice,
            final long x,
            final long y,
            final long width,
            final long height,
            final long bytesPerRow,
            final long bytesPerImage
    ) {
        try {
            MTLBlitCommandEncoderCopyFromTextureToBuffer.invokeExact(
                    segment(blitEncoder),
                    segment(sourceTexture),
                    segment(destinationBuffer),
                    destinationOffset,
                    mipLevel,
                    slice,
                    x,
                    y,
                    width,
                    height,
                    bytesPerRow,
                    bytesPerImage
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLBlitCommandEncoder_copyFromTextureToBuffer", throwable);
        }
    }

    public static int metallum_gi_visual_image_copy_v1(
            final MemorySegment commandBuffer, final MemorySegment blit,
            final MemorySegment source, final MemorySegment destination,
            final long x, final long y, final long width, final long height, final long rowBytes
    ) {
        try {
            return (int) GiVisualImageCopy.invokeExact(
                    segment(commandBuffer), segment(blit), segment(source), segment(destination),
                    x, y, width, height, rowBytes
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_gi_visual_image_copy_v1", throwable);
        }
    }

    public static MemorySegment metallum_create_buffer(final MemorySegment device, final long length, final long options) {
        try {
            return (MemorySegment) createBuffer.invokeExact(segment(device), length, options);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_create_buffer", throwable);
        }
    }

    public static MemorySegment metallum_create_static_geometry_buffer(
            final MemorySegment device,
            final long length
    ) {
        try {
            return (MemorySegment) createStaticGeometryBuffer.invokeExact(segment(device), length);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_create_static_geometry_buffer", throwable);
        }
    }

    public static MemorySegment metallum_create_texture_2d(
            final MemorySegment device,
            final MTLPixelFormat pixelFormat,
            final long width,
            final long height,
            final long depthOrLayers,
            final long mipLevels,
            final long cubeCompatible,
            final long usage,
            final MTLStorageMode storageMode,
            final boolean trackedHazards,
            final String label
    ) {
        try (Arena arena = Arena.ofConfined()) {
            return (MemorySegment) createTexture2d.invokeExact(
                    segment(device),
                    pixelFormat.value,
                    width,
                    height,
                    depthOrLayers,
                    mipLevels,
                    cubeCompatible,
                    usage,
                    storageMode.value,
                    trackedHazards ? 1 : 0,
                    toCString(arena, label)
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_create_texture_2d", throwable);
        }
    }

    public static MemorySegment metallum_create_texture_view(final MemorySegment texture, final long baseMipLevel, final long mipLevelCount) {
        try {
            return (MemorySegment) createTextureView.invokeExact(segment(texture), baseMipLevel, mipLevelCount);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_create_texture_view", throwable);
        }
    }

    public static MemorySegment metallum_create_buffer_texture_view(
            final MemorySegment buffer,
            final long pixelFormat,
            final long offset,
            final long width,
            final long height,
            final long bytesPerRow
    ) {
        try {
            return (MemorySegment) createBufferTextureView.invokeExact(segment(buffer), pixelFormat, offset, width, height, bytesPerRow);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_create_buffer_texture_view", throwable);
        }
    }

    public static MemorySegment metallum_create_sampler(
            final MemorySegment device,
            final MTLSamplerAddressMode addressModeU,
            final MTLSamplerAddressMode addressModeV,
            final MTLSamplerMinMagFilter minFilter,
            final MTLSamplerMinMagFilter magFilter,
            final MTLSamplerMipFilter mipFilter,
            final MTLCompareFunction compareFunction,
            final int maxAnisotropy,
            final double lodMaxClamp,
            final double lodBias
    ) {
        try {
            return (MemorySegment) createSampler.invokeExact(
                    segment(device),
                    addressModeU.value,
                    addressModeV.value,
                    minFilter.value,
                    magFilter.value,
                    mipFilter.value,
                    compareFunction.value,
                    maxAnisotropy,
                    lodMaxClamp,
                    lodBias
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_create_sampler", throwable);
        }
    }

    public static MemorySegment MTLDevice_makeDepthStencilState(final MemorySegment device, final MTLCompareFunction depthCompareOp, final int writeDepth) {
        try {
            return (MemorySegment) MTLDeviceMakeDepthStencilState.invokeExact(segment(device), depthCompareOp.value, writeDepth);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLDevice_makeDepthStencilState", throwable);
        }
    }

    public static MemorySegment MTLCommandBuffer_makeRenderCommandEncoder(
            final MemorySegment commandBuffer,
            final MemorySegment colorTexture,
            final MemorySegment semanticTexture,
            final MemorySegment depthTexture,
            final double viewportWidth,
            final double viewportHeight,
            final int colorLoadAction,
            final float clearColorRed,
            final float clearColorGreen,
            final float clearColorBlue,
            final float clearColorAlpha,
            final int clearSemanticEnabled,
            final int clearDepthEnabled,
            final double clearDepth,
            final int gpuTimingStage
    ) {
        try {
            return (MemorySegment) MTLCommandBufferMakeRenderCommandEncoder.invokeExact(
                    segment(commandBuffer),
                    segment(colorTexture),
                    segment(semanticTexture),
                    segment(depthTexture),
                    viewportWidth,
                    viewportHeight,
                    colorLoadAction,
                    clearColorRed,
                    clearColorGreen,
                    clearColorBlue,
                    clearColorAlpha,
                    clearSemanticEnabled,
                    clearDepthEnabled,
                    clearDepth,
                    gpuTimingStage
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLCommandBuffer_makeRenderCommandEncoder", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_clearDraw(
            final MemorySegment encoder,
            final MemorySegment colorTexture,
            final MemorySegment depthTexture,
            final double viewportWidth,
            final double viewportHeight,
            final int clearColorEnabled,
            final float clearColorRed,
            final float clearColorGreen,
            final float clearColorBlue,
            final float clearColorAlpha,
            final int clearDepthEnabled,
            final double clearDepth,
            final int x,
            final int y,
            final int width,
            final int height
    ) {
        try {
            MTLRenderCommandEncoderClearDraw.invokeExact(
                    segment(encoder),
                    segment(colorTexture),
                    segment(depthTexture),
                    viewportWidth,
                    viewportHeight,
                    clearColorEnabled,
                    clearColorRed,
                    clearColorGreen,
                    clearColorBlue,
                    clearColorAlpha,
                    clearDepthEnabled,
                    clearDepth,
                    x,
                    y,
                    width,
                    height
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_clearDraw", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_setRenderPipelineState(final MemorySegment encoder, final MemorySegment pipeline) {
        try {
            MTLRenderCommandEncoderSetRenderPipelineState.invokeExact(segment(encoder), segment(pipeline));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_setRenderPipelineState", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_setDepthStencilState(final MemorySegment encoder, final MemorySegment depthStencilState) {
        try {
            MTLRenderCommandEncoderSetDepthStencilState.invokeExact(segment(encoder), segment(depthStencilState));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_setDepthStencilState", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_setDepthBias(final MemorySegment encoder, final float depthBias, final float slopeScale, final float clamp) {
        try {
            MTLRenderCommandEncoderSetDepthBias.invokeExact(segment(encoder), depthBias, slopeScale, clamp);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_setDepthBias", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_setFrontFacingWinding(final MemorySegment encoder, final long clockwise) {
        try {
            MTLRenderCommandEncoderSetFrontFacingWinding.invokeExact(segment(encoder), clockwise);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_setFrontFacingWinding", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_setCullMode(final MemorySegment encoder, final long cullMode) {
        try {
            MTLRenderCommandEncoderSetCullMode.invokeExact(segment(encoder), cullMode);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_setCullMode", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_setTriangleFillMode(final MemorySegment encoder, final long lines) {
        try {
            MTLRenderCommandEncoderSetTriangleFillMode.invokeExact(segment(encoder), lines);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_setTriangleFillMode", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_setBuffer(final MemorySegment encoder, final MemorySegment buffer, final long offset, final long index, final int stageMask) {
        try {
            MTLRenderCommandEncoderSetBuffer.invokeExact(segment(encoder), segment(buffer), offset, index, stageMask);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_setBuffer", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_setRegisteredBuffer(final MemorySegment encoder, final MemorySegment buffer, final long offset, final long index, final int stageMask) {
        try {
            MTLRenderCommandEncoderSetRegisteredBuffer.invokeExact(segment(encoder), segment(buffer), offset, index, stageMask);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_setRegisteredBuffer", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_setBufferOffset(final MemorySegment encoder, final long offset, final long index, final int stageMask) {
        try {
            MTLRenderCommandEncoderSetBufferOffset.invokeExact(segment(encoder), offset, index, stageMask);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_setBufferOffset", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_setTexture(final MemorySegment encoder, final MemorySegment texture, final long index, final int stageMask) {
        try {
            MTLRenderCommandEncoderSetTexture.invokeExact(segment(encoder), segment(texture), index, stageMask);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_setTexture", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_setSampler(final MemorySegment encoder, final MemorySegment sampler, final long index, final int stageMask) {
        try {
            MTLRenderCommandEncoderSetSampler.invokeExact(segment(encoder), segment(sampler), index, stageMask);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_setSampler", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_setTextureAndSampler(final MemorySegment encoder, final MemorySegment texture, final MemorySegment sampler, final long index, final int stageMask) {
        try {
            MTLRenderCommandEncoderSetTextureAndSampler.invokeExact(segment(encoder), segment(texture), segment(sampler), index, stageMask);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_setTextureAndSampler", throwable);
        }
    }

    public static int MTLRenderCommandEncoder_applyResourceBindings(
            final MemorySegment encoder,
            final MemorySegment packet,
            final long packetCapacityBytes
    ) {
        try {
            return (int) MTLRenderCommandEncoderApplyResourceBindings.invokeExact(
                    segment(encoder),
                    segment(packet),
                    packetCapacityBytes
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_applyResourceBindings_v1", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_setScissorRect(final MemorySegment encoder, final long x, final long y, final long width, final long height) {
        try {
            MTLRenderCommandEncoderSetScissorRect.invokeExact(segment(encoder), x, y, width, height);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_setScissorRect", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_drawPrimitives(
            final MemorySegment encoder,
            final long primitiveType,
            final long firstVertex,
            final long vertexCount,
            final long instanceCount,
            final long baseInstance
    ) {
        try {
            MTLRenderCommandEncoderDrawPrimitives.invokeExact(segment(encoder), primitiveType, firstVertex, vertexCount, instanceCount, baseInstance);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_drawPrimitives", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_drawIndexedPrimitives(
            final MemorySegment encoder,
            final long primitiveType,
            final long indexCount,
            final long indexType,
            final MemorySegment indexBuffer,
            final long indexBufferOffset,
            final long instanceCount,
            final long baseVertex,
            final long baseInstance
    ) {
        try {
            MTLRenderCommandEncoderDrawIndexedPrimitives.invokeExact(
                    segment(encoder),
                    primitiveType,
                    indexCount,
                    indexType,
                    segment(indexBuffer),
                    indexBufferOffset,
                    instanceCount,
                    baseVertex,
                    baseInstance
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_drawIndexedPrimitives", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_multiDrawIndexed(
            final MemorySegment encoder,
            final long primitiveType,
            final long indexType,
            final MemorySegment indexBuffer,
            final MemorySegment firstIndexOffsets,
            final MemorySegment indexCounts,
            final MemorySegment vertexOffsets,
            final long drawCount,
            final long instanceCount,
            final long baseInstance
    ) {
        try {
            MTLRenderCommandEncoderMultiDrawIndexed.invokeExact(
                    segment(encoder),
                    primitiveType,
                    indexType,
                    segment(indexBuffer),
                    segment(firstIndexOffsets),
                    segment(indexCounts),
                    segment(vertexOffsets),
                    drawCount,
                    instanceCount,
                    baseInstance
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_multiDrawIndexed", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_drawIndexedPrimitivesIndirect(
            final MemorySegment encoder,
            final long primitiveType,
            final long indexType,
            final MemorySegment indexBuffer,
            final MemorySegment indirectBuffer,
            final long indirectBufferOffset,
            final long drawCount,
            final long stride
    ) {
        try {
            MTLRenderCommandEncoderDrawIndexedPrimitivesIndirect.invokeExact(
                    segment(encoder),
                    primitiveType,
                    indexType,
                    segment(indexBuffer),
                    segment(indirectBuffer),
                    indirectBufferOffset,
                    drawCount,
                    stride
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_drawIndexedPrimitivesIndirect", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_drawPrimitivesIndirect(
            final MemorySegment encoder,
            final long primitiveType,
            final MemorySegment indirectBuffer,
            final long indirectBufferOffset,
            final long drawCount,
            final long stride
    ) {
        try {
            MTLRenderCommandEncoderDrawPrimitivesIndirect.invokeExact(
                    segment(encoder),
                    primitiveType,
                    segment(indirectBuffer),
                    indirectBufferOffset,
                    drawCount,
                    stride
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_drawPrimitivesIndirect", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_drawIndexedPrimitivesTriangleFan(
            final MemorySegment encoder,
            final MemorySegment indexBuffer,
            final MemorySegment fanIndexBuffer,
            final long fanIndexBufferOffset,
            final long indexType,
            final long indexBufferOffset,
            final long indexCount,
            final long baseVertex,
            final long instanceCount,
            final long baseInstance
    ) {
        try {
            MTLRenderCommandEncoderDrawIndexedPrimitivesTriangleFan.invokeExact(
                    segment(encoder),
                    segment(indexBuffer),
                    segment(fanIndexBuffer),
                    fanIndexBufferOffset,
                    indexType,
                    indexBufferOffset,
                    indexCount,
                    baseVertex,
                    instanceCount,
                    baseInstance
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_drawIndexedPrimitivesTriangleFan", throwable);
        }
    }

    public static void MTLCommandBuffer_clearColorDepthTexturesRegion(
            final MemorySegment commandBuffer,
            final MemorySegment colorTexture,
            final float clearColorRed,
            final float clearColorGreen,
            final float clearColorBlue,
            final float clearColorAlpha,
            final MemorySegment depthTexture,
            final double clearDepth,
            final int x,
            final int y,
            final int width,
            final int height,
            final MemorySegment globalFence
    ) {
        try {
            MTLCommandBufferClearColorDepthTexturesRegion.invokeExact(
                    segment(commandBuffer),
                    segment(colorTexture),
                    clearColorRed,
                    clearColorGreen,
                    clearColorBlue,
                    clearColorAlpha,
                    segment(depthTexture),
                    clearDepth,
                    x,
                    y,
                    width,
                    height,
                    segment(globalFence)
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLCommandBuffer_clearColorDepthTexturesRegion", throwable);
        }
    }

    public static MemorySegment metallum_MTLVertexDescriptor_create() {
        try {
            return (MemorySegment) MTLVertexDescriptorCreate.invokeExact();
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLVertexDescriptor_create", throwable);
        }
    }

    public static void metallum_MTLVertexDescriptor_setAttribute(
            final MemorySegment desc,
            final long index,
            final long format,
            final long offset,
            final long bufferIndex
    ) {
        try {
            MTLVertexDescriptorSetAttribute.invokeExact(segment(desc), index, format, offset, bufferIndex);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLVertexDescriptor_setAttribute", throwable);
        }
    }

    public static void metallum_MTLVertexDescriptor_setLayout(
            final MemorySegment desc,
            final long bufferIndex,
            final long stride,
            final long stepFunction,
            final long stepRate
    ) {
        try {
            MTLVertexDescriptorSetLayout.invokeExact(segment(desc), bufferIndex, stride, stepFunction, stepRate);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLVertexDescriptor_setLayout", throwable);
        }
    }

    public static MemorySegment metallum_MTLRenderPipelineDescriptor_create() {
        try {
            return (MemorySegment) MTLRenderPipelineDescriptorCreate.invokeExact();
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderPipelineDescriptor_create", throwable);
        }
    }

    public static MemorySegment metallum_create_shader_function(
            final MemorySegment device,
            final String source,
            final String entryPoint
    ) {
        try (Arena arena = Arena.ofConfined()) {
            return (MemorySegment) createShaderFunction.invokeExact(
                    segment(device),
                    toCString(arena, source),
                    toCString(arena, entryPoint)
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_create_shader_function", throwable);
        }
    }


    public static MemorySegment createTerrainShaderFunction(
            final MemorySegment device, final String entryPoint,
            final int features, final int pass, final int reflectionMode
    ) {
        try (Arena arena = Arena.ofConfined()) {
            return (MemorySegment) createTerrainShaderFunction.invokeExact(
                    segment(device), toCString(arena, entryPoint), features, pass, reflectionMode
            );
        } catch (Throwable failure) {
            throw bridgeFailure("metallum_create_terrain_shader_function_v1", failure);
        }
    }

    public static MemorySegment[] createShaderFunctionsBatch(
            final MemorySegment device, final String[] sources, final String[] entries
    ) {
        int count = sources.length;
        if (createShaderFunctionsBatch == null || count < 2 || count > 4 || entries.length != count) return null;
        try (Arena arena = Arena.ofConfined()) {
            var sourcePointers = arena.allocate(ValueLayout.ADDRESS, count);
            var entryPointers = arena.allocate(ValueLayout.ADDRESS, count);
            var output = arena.allocate(ValueLayout.ADDRESS, count);
            for (int i = 0; i < count; i++) {
                sourcePointers.setAtIndex(ValueLayout.ADDRESS, i, toCString(arena, sources[i]));
                entryPointers.setAtIndex(ValueLayout.ADDRESS, i, toCString(arena, entries[i]));
            }
            int status = (int) createShaderFunctionsBatch.invokeExact(
                    segment(device), sourcePointers, entryPointers, count, output);
            if (status == 0) return null;
            var result = new MemorySegment[count];
            for (int i = 0; i < count; i++) result[i] = output.getAtIndex(ValueLayout.ADDRESS, i);
            return result;
        } catch (Throwable failure) {
            throw bridgeFailure("metallum_create_shader_functions_batch_v1", failure);
        }
    }

    public static boolean beginPreflightBinaryArchive(
            final MemorySegment device, final String directory, final String fingerprint
    ) {
        if (beginPreflightBinaryArchive == null || endPreflightBinaryArchive == null) return false;
        try (Arena arena = Arena.ofConfined()) {
            beginPreflightBinaryArchive.invokeExact(
                    segment(device), toCString(arena, directory), toCString(arena, fingerprint));
            return true;
        } catch (Throwable failure) {
            throw bridgeFailure("metallum_preflight_binary_archive_begin_v1", failure);
        }
    }

    public static void endPreflightBinaryArchive(final MemorySegment device) {
        try {
            endPreflightBinaryArchive.invokeExact(segment(device));
        } catch (Throwable failure) {
            throw bridgeFailure("metallum_preflight_binary_archive_end_v1", failure);
        }
    }

    public static MemorySegment metallum_local_god_ray_depth_reduction_pipeline_create(
            final MemorySegment device
    ) {
        if (localGodRayDepthReductionPipelineCreate == null) return MemorySegment.NULL;
        try {
            return (MemorySegment) localGodRayDepthReductionPipelineCreate.invokeExact(segment(device));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_local_god_ray_depth_reduction_pipeline_create", throwable);
        }
    }

    public static int metallum_local_god_ray_depth_reduction_encode(
            final MemorySegment commandBuffer,
            final MemorySegment pipeline,
            final MemorySegment sourceDepth,
            final MemorySegment reducedDepth,
            final int sourceWidth,
            final int sourceHeight,
            final int targetWidth,
            final int targetHeight,
            final int tileX,
            final int tileY,
            final int tileWidth,
            final int tileHeight
    ) {
        if (localGodRayDepthReductionEncode == null) return 0;
        try {
            return (int) localGodRayDepthReductionEncode.invokeExact(
                    segment(commandBuffer), segment(pipeline), segment(sourceDepth), segment(reducedDepth),
                    (long) sourceWidth, (long) sourceHeight, (long) targetWidth, (long) targetHeight,
                    (long) tileX, (long) tileY, (long) tileWidth, (long) tileHeight
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_local_god_ray_depth_reduction_encode", throwable);
        }
    }

    public static void metallum_MTLRenderPipelineDescriptor_setCompiledFunctions(
            final MemorySegment desc,
            final MemorySegment vertexFunction,
            final MemorySegment fragmentFunction
    ) {
        try {
            MTLRenderPipelineDescriptorSetCompiledFunctions.invokeExact(
                    segment(desc),
                    segment(vertexFunction),
                    segment(fragmentFunction)
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderPipelineDescriptor_setCompiledFunctions", throwable);
        }
    }

    public static void metallum_MTLRenderPipelineDescriptor_setVertexDescriptor(
            final MemorySegment desc,
            final MemorySegment vertexDesc
    ) {
        try {
            MTLRenderPipelineDescriptorSetVertexDescriptor.invokeExact(segment(desc), segment(vertexDesc));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderPipelineDescriptor_setVertexDescriptor", throwable);
        }
    }

    public static void metallum_MTLRenderPipelineDescriptor_setAttachmentFormats(
            final MemorySegment desc,
            final MTLPixelFormat colorFormat,
            final MTLPixelFormat semanticFormat,
            final MTLPixelFormat depthFormat,
            final MTLPixelFormat stencilFormat
    ) {
        try {
            MTLRenderPipelineDescriptorSetAttachmentFormats.invokeExact(
                    segment(desc),
                    colorFormat.value,
                    semanticFormat.value,
                    depthFormat.value,
                    stencilFormat.value
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderPipelineDescriptor_setAttachmentFormats", throwable);
        }
    }

    public static void metallum_MTLRenderPipelineDescriptor_setBlendState(
            final MemorySegment desc,
            final int attachmentIndex,
            final int enabled,
            final long srcRgb,
            final long dstRgb,
            final long opRgb,
            final long srcAlpha,
            final long dstAlpha,
            final long opAlpha,
            final long writeMask
    ) {
        try {
            MTLRenderPipelineDescriptorSetBlendState.invokeExact(
                    segment(desc),
                    attachmentIndex,
                    enabled,
                    srcRgb,
                    dstRgb,
                    opRgb,
                    srcAlpha,
                    dstAlpha,
                    opAlpha,
                    writeMask
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderPipelineDescriptor_setBlendState", throwable);
        }
    }

    public static MemorySegment metallum_MTLDevice_makeRenderPipelineState(
            final MemorySegment device,
            final MemorySegment descriptor
    ) {
        try {
            return (MemorySegment) MTLDeviceMakeRenderPipelineState.invokeExact(segment(device), segment(descriptor));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLDevice_makeRenderPipelineState", throwable);
        }
    }

    /** Returns null only when the optional batch API is unavailable or rejected before submission. */
    public static MemorySegment[] makeRenderPipelineStatesBatch(
            final MemorySegment device, final MemorySegment[] descriptors
    ) {
        if (MTLDeviceMakeRenderPipelineStatesBatch == null || descriptors.length == 0 || descriptors.length > 4) return null;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment input = arena.allocate(ValueLayout.ADDRESS, descriptors.length);
            MemorySegment output = arena.allocate(ValueLayout.ADDRESS, descriptors.length);
            for (int i = 0; i < descriptors.length; i++) input.setAtIndex(ValueLayout.ADDRESS, i, descriptors[i]);
            int status = (int) MTLDeviceMakeRenderPipelineStatesBatch.invokeExact(
                    segment(device), input, descriptors.length, output);
            if (status == 0) return null;
            MemorySegment[] result = new MemorySegment[descriptors.length];
            for (int i = 0; i < result.length; i++) result[i] = output.getAtIndex(ValueLayout.ADDRESS, i);
            return result;
        } catch (Throwable failure) {
            throw bridgeFailure("metallum_MTLDevice_makeRenderPipelineStatesBatch_v1", failure);
        }
    }

    public static boolean metallum_configure_layer(
            final MemorySegment layer,
            final double width,
            final double height,
            final int immediatePresentMode,
            final int outputMode,
            final float contentHeadroom
    ) {
        try {
            return (int) configureLayer.invokeExact(
                    segment(layer),
                    width,
                    height,
                    immediatePresentMode,
                    outputMode,
                    contentHeadroom
            ) != 0;
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_configure_layer", throwable);
        }
    }

    public static boolean metallum_update_layer_contents_headroom(
            final MemorySegment layer,
            final float contentHeadroom
    ) {
        try {
            return (int) updateLayerContentsHeadroom.invokeExact(segment(layer), contentHeadroom) != 0;
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_update_layer_contents_headroom", throwable);
        }
    }

    public static int MTLCommandBuffer_encodePresentTextureToDrawable(
            final MemorySegment commandBuffer,
            final MemorySegment layer,
            final MemorySegment sourceTexture,
            final MemorySegment sceneTexture,
            final MemorySegment sceneDepthTexture,
            final MemorySegment semanticTexture,
            final MemorySegment uiTexture,
            final MemorySegment globalFence,
            final int spatialHdrPrecomposed,
            final int outputMode,
            final int sourceEncoding,
            final int materialGenerationActive,
            final int diagnosticPattern,
            final float currentHeadroom,
            final float hdrStrength,
            final float bloomStrength
    ) {
        try {
            return (int) MTLCommandBufferEncodePresentTextureToDrawable.invokeExact(
                    segment(commandBuffer),
                    segment(layer),
                    segment(sourceTexture),
                    segment(sceneTexture),
                    segment(sceneDepthTexture),
                    segment(semanticTexture),
                    segment(uiTexture),
                    segment(globalFence),
                    spatialHdrPrecomposed,
                    outputMode,
                    sourceEncoding,
                    materialGenerationActive,
                    diagnosticPattern,
                    currentHeadroom,
                    hdrStrength,
                    bloomStrength
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLCommandBuffer_encodePresentTextureToDrawable", throwable);
        }
    }

    public static void metallum_publish_temporal_first_person_depth(
            final MemorySegment commandBuffer, final MemorySegment depth
    ) {
        try {
            publishTemporalFirstPersonDepth.invokeExact(segment(commandBuffer), segment(depth));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_publish_temporal_first_person_depth", throwable);
        }
    }

    public static int MTLCommandBuffer_encodeHdrUiBackdrop(
            final MemorySegment commandBuffer,
            final MemorySegment sourceTexture,
            final MemorySegment destinationTexture,
            final MemorySegment sceneDepthTexture,
            final MemorySegment semanticTexture,
            final MemorySegment globalFence,
            final int sourceEncoding,
            final boolean materialGenerationActive,
            final boolean spatialScalingEnabled,
            final boolean hdrPrecomposeEnabled,
            final boolean perceptualScalingEnabled,
            final boolean deferSpatialHdrUiSeed,
            final float currentHeadroom,
            final float hdrStrength,
            final float bloomStrength
    ) {
        try {
            return (int) MTLCommandBufferEncodeHdrUiBackdrop.invokeExact(
                    segment(commandBuffer),
                    segment(sourceTexture),
                    segment(destinationTexture),
                    segment(sceneDepthTexture),
                    segment(semanticTexture),
                    segment(globalFence),
                    sourceEncoding,
                    materialGenerationActive ? 1 : 0,
                    spatialScalingEnabled ? 1 : 0,
                    hdrPrecomposeEnabled ? 1 : 0,
                    perceptualScalingEnabled ? 1 : 0,
                    deferSpatialHdrUiSeed ? 1 : 0,
                    currentHeadroom,
                    hdrStrength,
                    bloomStrength
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLCommandBuffer_encodeHdrUiBackdrop", throwable);
        }
    }

    public static int MTLRenderCommandEncoder_encodePreparedHdrUiBackdrop(
            final MemorySegment commandBuffer,
            final MemorySegment encoder,
            final MemorySegment sourceTexture,
            final MemorySegment destinationTexture,
            final MTLPixelFormat depthFormat,
            final MTLPixelFormat stencilFormat
    ) {
        try {
            return (int) MTLRenderCommandEncoderEncodePreparedHdrUiBackdrop.invokeExact(
                    segment(commandBuffer),
                    segment(encoder),
                    segment(sourceTexture),
                    segment(destinationTexture),
                    depthFormat.value,
                    stencilFormat.value
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLRenderCommandEncoder_encodePreparedHdrUiBackdrop", throwable);
        }
    }

    public static int MTLCommandBuffer_materializePreparedHdrUiBackdrop(
            final MemorySegment commandBuffer,
            final MemorySegment sourceTexture,
            final MemorySegment destinationTexture,
            final MemorySegment globalFence
    ) {
        try {
            return (int) MTLCommandBufferMaterializePreparedHdrUiBackdrop.invokeExact(
                    segment(commandBuffer),
                    segment(sourceTexture),
                    segment(destinationTexture),
                    segment(globalFence)
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLCommandBuffer_materializePreparedHdrUiBackdrop", throwable);
        }
    }

    public static int MTLCommandBuffer_encodeCoherentMenuBlur(
            final MemorySegment commandBuffer,
            final MemorySegment sourceTexture,
            final MemorySegment uiTexture,
            final MemorySegment globalFence,
            final float radius,
            final float currentHeadroom
    ) {
        try {
            return (int) MTLCommandBufferEncodeCoherentMenuBlur.invokeExact(
                    segment(commandBuffer),
                    segment(sourceTexture),
                    segment(uiTexture),
                    segment(globalFence),
                    radius,
                    currentHeadroom
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLCommandBuffer_encodeCoherentMenuBlur", throwable);
        }
    }

    public static int MTLCommandBuffer_encodeSpatialScreenshot(
            final MemorySegment commandBuffer,
            final MemorySegment rawSceneTexture,
            final MemorySegment uiTexture,
            final MemorySegment destinationTexture,
            final MemorySegment globalFence,
            final int sourceEncoding,
            final float currentHeadroom
    ) {
        try {
            return (int) MTLCommandBufferEncodeSpatialScreenshot.invokeExact(
                    segment(commandBuffer),
                    segment(rawSceneTexture),
                    segment(uiTexture),
                    segment(destinationTexture),
                    segment(globalFence),
                    sourceEncoding,
                    currentHeadroom
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_MTLCommandBuffer_encodeSpatialScreenshot", throwable);
        }
    }

    public static void metallum_release_object(final MemorySegment object) {
        try {
            releaseObject.invokeExact(segment(object));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_release_object", throwable);
        }
    }

    public static void metallum_release_static_geometry_buffer(final MemorySegment buffer) {
        try {
            releaseStaticGeometryBuffer.invokeExact(segment(buffer));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_release_static_geometry_buffer", throwable);
        }
    }

    public static MemorySegment metallum_create_fence(final MemorySegment device) {
        try {
            return (MemorySegment) createFence.invokeExact(segment(device));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_create_fence", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_updateFence(final MemorySegment encoder, final MemorySegment fence, final long stages) {
        try {
            MTLRenderCommandEncoderUpdateFence.invokeExact(segment(encoder), segment(fence), stages);
        } catch (Throwable throwable) {
            throw bridgeFailure("MTLRenderCommandEncoder_updateFence", throwable);
        }
    }

    public static void MTLRenderCommandEncoder_waitForFence(final MemorySegment encoder, final MemorySegment fence, final long stages) {
        try {
            MTLRenderCommandEncoderWaitForFence.invokeExact(segment(encoder), segment(fence), stages);
        } catch (Throwable throwable) {
            throw bridgeFailure("MTLRenderCommandEncoder_waitForFence", throwable);
        }
    }

    public static void MTLBlitCommandEncoder_updateFence(final MemorySegment encoder, final MemorySegment fence) {
        try {
            MTLBlitCommandEncoderUpdateFence.invokeExact(segment(encoder), segment(fence));
        } catch (Throwable throwable) {
            throw bridgeFailure("MTLBlitCommandEncoder_updateFence", throwable);
        }
    }

    public static void MTLBlitCommandEncoder_waitForFence(final MemorySegment encoder, final MemorySegment fence) {
        try {
            MTLBlitCommandEncoderWaitForFence.invokeExact(segment(encoder), segment(fence));
        } catch (Throwable throwable) {
            throw bridgeFailure("MTLBlitCommandEncoder_waitForFence", throwable);
        }
    }

    public static MemorySegment metallum_get_buffer_contents(final MemorySegment buffer) {
        try {
            return (MemorySegment) getBufferContents.invokeExact(segment(buffer));
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_get_buffer_contents", throwable);
        }
    }

    public static int metallum_set_post_process_config_v1(
            final MemorySegment device,
            final int tonemapOperator,
            final float exposureEv,
            final boolean autoExposureEnabled,
            final float autoExposureMinEv,
            final float autoExposureMaxEv,
            final float autoExposureSpeed,
            final float contrast,
            final float saturation,
            final float vibrance,
            final float whiteBalanceTemp,
            final float whiteBalanceTint,
            final float vignetteStrength,
            final float lutStrength
    ) {
        try {
            return (int) metallumSetPostProcessConfigV1.invokeExact(
                    segment(device),
                    tonemapOperator,
                    exposureEv,
                    autoExposureEnabled ? 1 : 0,
                    autoExposureMinEv,
                    autoExposureMaxEv,
                    autoExposureSpeed,
                    contrast,
                    saturation,
                    vibrance,
                    whiteBalanceTemp,
                    whiteBalanceTint,
                    vignetteStrength,
                    lutStrength
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_set_post_process_config_v1", throwable);
        }
    }

    public static int metallum_select_cached_lut_3d_v1(
            final MemorySegment device,
            final long cacheKey
    ) {
        try {
            return (int) metallumSelectCachedLut3dV1.invokeExact(segment(device), cacheKey);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_select_cached_lut_3d_v1", throwable);
        }
    }

    public static int metallum_is_lut_3d_cached_v1(
            final MemorySegment device,
            final long cacheKey
    ) {
        try {
            return (int) metallumIsLut3dCachedV1.invokeExact(segment(device), cacheKey);
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_is_lut_3d_cached_v1", throwable);
        }
    }

    public static int metallum_upload_lut_3d_v1(
            final MemorySegment device,
            final long cacheKey,
            final int size,
            final float[] rgbFloats,
            final float minR,
            final float minG,
            final float minB,
            final float maxR,
            final float maxG,
            final float maxB
    ) {
        return invokeUploadLut3d(metallumUploadLut3dV1, "metallum_upload_lut_3d_v1",
                device, cacheKey, size, rgbFloats, minR, minG, minB, maxR, maxG, maxB);
    }

    public static int metallum_cache_lut_3d_v1(
            final MemorySegment device,
            final long cacheKey,
            final int size,
            final float[] rgbFloats,
            final float minR,
            final float minG,
            final float minB,
            final float maxR,
            final float maxG,
            final float maxB
    ) {
        return invokeUploadLut3d(metallumCacheLut3dV1, "metallum_cache_lut_3d_v1",
                device, cacheKey, size, rgbFloats, minR, minG, minB, maxR, maxG, maxB);
    }

    private static int invokeUploadLut3d(
            final MethodHandle handle,
            final String symbolName,
            final MemorySegment device,
            final long cacheKey,
            final int size,
            final float[] rgbFloats,
            final float minR,
            final float minG,
            final float minB,
            final float maxR,
            final float maxG,
            final float maxB
    ) {
        if (rgbFloats == null || size < 2 || rgbFloats.length != size * size * size * 3) {
            return -1;
        }
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment nativeFloats = arena.allocateFrom(ValueLayout.JAVA_FLOAT, rgbFloats);
            return (int) handle.invokeExact(
                    segment(device),
                    cacheKey,
                    size,
                    nativeFloats,
                    rgbFloats.length,
                    minR,
                    minG,
                    minB,
                    maxR,
                    maxG,
                    maxB
            );
        } catch (Throwable throwable) {
            throw bridgeFailure(symbolName, throwable);
        }
    }

    public static int metallum_render_style_preview_v1(
            final MemorySegment device,
            final MemorySegment commandBuffer,
            final MemorySegment fence,
            final MemorySegment targetTexture,
            final MemorySegment uniformsBytes,
            final int uniformsLength,
            final long baseLutKey,
            final long draftLutKey,
            final MemorySegment blockAtlasTexture,
            final MemorySegment atlasRectsBytes,
            final int atlasRectsLength
    ) {
        try {
            return (int) metallumRenderStylePreviewV1.invokeExact(
                    segment(device),
                    segment(commandBuffer),
                    segment(fence),
                    segment(targetTexture),
                    segment(uniformsBytes),
                    uniformsLength,
                    baseLutKey,
                    draftLutKey,
                    segment(blockAtlasTexture),
                    segment(atlasRectsBytes),
                    atlasRectsLength
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_render_style_preview_v1", throwable);
        }
    }

    public static int metallum_capture_live_world_preview_v1(
            final MemorySegment device,
            final MemorySegment commandBuffer,
            final MemorySegment fence,
            final MemorySegment sourceTexture,
            final MemorySegment destinationTexture,
            final boolean applyColorGrading,
            final int sourceEncoding,
            final float currentHeadroom
    ) {
        try {
            return (int) metallumCaptureLiveWorldPreviewV1.invokeExact(
                    segment(device),
                    segment(commandBuffer),
                    segment(fence),
                    segment(sourceTexture),
                    segment(destinationTexture),
                    applyColorGrading ? 1 : 0,
                    sourceEncoding,
                    currentHeadroom
            );
        } catch (Throwable throwable) {
            throw bridgeFailure("metallum_capture_live_world_preview_v1", throwable);
        }
    }

    public static ByteBuffer nativeByteBufferView(final MemorySegment pointer, final long byteSize) {
        if (pointer == null || pointer.address() == 0L) {
            throw new IllegalArgumentException("Cannot create a ByteBuffer view for a null native pointer");
        }
        if (byteSize < 0L) {
            throw new IllegalArgumentException("Byte size must be non-negative");
        }
        return MemorySegment.ofAddress(pointer.address()).reinterpret(byteSize).asByteBuffer();
    }

    private static MemorySegment segment(final MemorySegment pointer) {
        return pointer == null || pointer.address() == 0L ? MemorySegment.NULL : pointer;
    }

    /** Prevents a caller-supplied native byte count from exceeding its actual FFM segment. */
    private static void requireDestinationBounds(
            final MemorySegment destination,
            final long destinationBytes,
            final String label
    ) {
        if (destination == null || destinationBytes < 0L
                || destinationBytes > destination.byteSize()) {
            throw new IllegalArgumentException(
                    label + " destination byte count exceeds its MemorySegment"
            );
        }
    }

    private static MemorySegment toCString(final Arena arena, final String value) {
        return value == null ? MemorySegment.NULL : arena.allocateFrom(value);
    }

    public static boolean isNullHandle(@Nullable final MemorySegment pointer) {
        return pointer == null || pointer.address() == 0L;
    }

    private static RuntimeException bridgeFailure(final String symbol, final Throwable throwable) {
        return new IllegalStateException("Native bridge call failed: " + symbol, throwable);
    }
}
