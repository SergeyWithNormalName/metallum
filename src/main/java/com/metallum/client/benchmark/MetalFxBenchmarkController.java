package com.metallum.client.benchmark;

import static com.metallum.client.benchmark.BenchmarkEnvironment.*;
import static com.metallum.client.benchmark.FrameInterpolationCounters.*;
import static com.metallum.client.benchmark.FrameInterpolationAcceptance.frameInterpolationTransportCounterDelta;

import com.metallum.client.metal.render.SourcePresentationDisposition;
import com.metallum.client.metal.render.FrameInterpolationCommitBoundary;

import com.metallum.Metallum;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.metal.render.MetalGpuTiming;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metalfx.BenchmarkScalingMode;
import com.metallum.client.metalfx.MetalFxUpscaling;
import com.metallum.client.lighting.AdvancedLight;
import com.metallum.client.lighting.AdvancedLightRegistry;
import com.metallum.client.lighting.AdvancedLightingRuntime;
import com.metallum.client.gi.live.GiLiveCoordinator;
import com.metallum.client.gi.live.GiLiveLayout;
import com.metallum.client.gi.live.GiLiveGpuResources;
import com.metallum.client.gi.live.GiLiveRuntime;
import com.metallum.client.gi.live.GiVisualImageProbe;
import com.metallum.client.gi.live.GiLiveReceiverShaderPatcher;
import com.metallum.client.gi.semantic.GiSemanticController;
import com.metallum.client.gi.semantic.GiSemanticFieldSnapshot;
import com.metallum.client.gi.semantic.GiSemanticTransportFieldView;
import com.metallum.client.gi.semantic.GiSemanticValidity;
import com.metallum.client.gi.source.GiDirectSourceLayout;
import com.metallum.client.gi.source.GiDirectSourceGpuResources;
import com.metallum.client.gi.source.GiDynamicSourceCollector;
import com.metallum.client.gi.source.GiEnvironmentSource;
import com.metallum.client.gi.source.GiStaticSourceSnapshot;
import com.metallum.client.gi.source.GiStaticSourceState;
import com.metallum.client.gi.transport.GiTransportRuntime;
import com.metallum.client.gi.receiver.CompactPositionCarrierSafety;
import com.metallum.client.gi.receiver.GiReceiverRuntime;
import com.metallum.client.hdr.HdrSceneState;
import com.metallum.client.lighting.reflection.FrozenReflectionFieldController;
import com.metallum.client.lighting.reflection.VertexReflectionExperiment;
import com.metallum.client.lighting.reflection.WaterReflectionQualityConfig;
import com.metallum.client.renderer.RendererConfig;
import com.metallum.client.renderer.interpolation.FrameInterpolationRuntimeStatus;
import com.metallum.client.compat.sodium.SodiumLightSidecar;
import com.metallum.client.compat.sodium.SodiumLightSidecarPacking;
import com.metallum.client.compat.sodium.SodiumRelightFastPath;
import com.metallum.client.compat.sodium.SodiumRelightOracle;
import com.metallum.client.compat.sodium.SodiumRelightPlanCache;
import com.metallum.client.compat.sodium.SodiumTerrainLightPatch;
import com.metallum.client.compat.sodium.SodiumTerrainStaticShadow;
import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.gui.screens.LoadingOverlay;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.GpuFormat;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.clock.ClockState;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CaveVines;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.gamerules.GameRules;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Environment-gated, deterministic 5K benchmark driver.
 *
 * <p>The mixin which owns this controller is not applied unless
 * {@code METALLUM_BENCHMARK=1}, so normal clients have no transformed hot path.
 */
public final class MetalFxBenchmarkController {
    private final NightStabilityWorkload nightStability = NightStabilityWorkload.fromEnvironment();
    private static final int WINDOW_FOCUS_RETRY_INTERVAL_FRAMES = 30;
    private static final int G4_ADMISSION_TIMEOUT_FRAMES = 240;
    private static final int G6_TORCH_ON_SCREENSHOT_MEASURED_FRAME = 400;
    private static final int VISUAL_PROBE_READY_TIMEOUT_FRAMES = 260;
    /** The async diagnostic has one command buffer and must settle long before capture frame 570. */
    private static final int VISUAL_PROBE_GPU_FIELD_TIMEOUT_FRAMES = 60;
    /** A moving receiver may make one readback stale; retry only a bounded number of fresh epochs. */
    private static final int VISUAL_PROBE_GPU_FIELD_MAX_ATTEMPTS = 3;
    private static final int VISUAL_PROBE_VIDEO_START_FRAME = 620;
    private static final int VISUAL_PROBE_VIDEO_END_FRAME = 780;
    private static final int VISUAL_PROBE_VIDEO_STEP_FRAMES = 4;
    private static final int VISUAL_PROBE_VIDEO_MAX_SCHEDULED_FRAMES = 40;
    private static final int VISUAL_PROBE_VIDEO_MIN_CAPTURED_FRAMES = 16;
    private static final String SSS_DIAGNOSTIC_ROUTE_ID = "hdrtest-sss-isolated-probe-v1";
    private static final String DENSE_CAVE_STAGE0_ROUTE_PREFIX = "dense-cave-stage0-v2-";
    private static final long DENSE_CAVE_TERRAIN_TIMEOUT_NANOS = 90_000_000_000L;
    private static final String DENSE_CAVE_STAGE0_FIXTURE_ID = "hdrtest-static-v1";
    private static final String DENSE_CAVE_STAGE0_FIXTURE_SHA256 =
            "a4a7e4fa34bed9e335856bc88f7ad1035ae1ba68e28851906ccaf9a65911e3c5";
    private static final int SSS_PROBE_MIN_X = 74;
    private static final int SSS_PROBE_MAX_X = 85;
    private static final int SSS_PROBE_MIN_Y = 73;
    private static final int SSS_PROBE_MAX_Y = 80;
    private static final int SSS_PROBE_MIN_Z = -102;
    private static final int SSS_PROBE_MAX_Z = -88;
    private static final int VISUAL_PROBE_MIN_X = 72;
    private static final int VISUAL_PROBE_MAX_X = 92;
    private static final int VISUAL_PROBE_MIN_Y = 74;
    private static final int VISUAL_PROBE_MAX_Y = 82;
    private static final int VISUAL_PROBE_MIN_Z = -120;
    private static final int VISUAL_PROBE_MAX_Z = -100;
    /**
     * Fixed G6 texels for {@code red-reflector-occluded-v1}.  They are deliberately owned by the
     * controller and passed verbatim to the GPU resource; no inferred clipmap identity enters this
     * benchmark request.
     */
    private static final int[] VISUAL_PROBE_GPU_FIELD_CASCADES = {0, 0, 0, 0, 0, 1, 2};
    private static final int[] VISUAL_PROBE_GPU_FIELD_WORLD_XS = {82, 82, 82, 84, 81, 82, 82};
    private static final int[] VISUAL_PROBE_GPU_FIELD_WORLD_YS = {76, 77, 78, 77, 76, 77, 77};
    private static final int[] VISUAL_PROBE_GPU_FIELD_WORLD_ZS = {-110, -110, -110, -110, -111, -110, -110};
    /** C0-only G3 probe: white receiver, red reflector, baffle, empty air and source cell. */
    private static final int[] VISUAL_PROBE_GPU_DIRECT_WORLD_XS = {82, 84, 81, 83, 80, 82, 82};
    private static final int[] VISUAL_PROBE_GPU_DIRECT_WORLD_YS = {77, 77, 76, 77, 75, 76, 78};
    private static final int[] VISUAL_PROBE_GPU_DIRECT_WORLD_ZS = {-110, -110, -111, -110, -112, -110, -110};
    private static final int G4_SOURCE_RECEIPT_FRAMES = 300;
    private static final int ROUTE_SERVER_CHECK_INTERVAL_FRAMES = 30;
    private static final int G6_MATRIX_RECEIPT_ORBIT = 1;
    private static final int G6_MATRIX_RECEIPT_LAVA = 1 << 1;
    private static final int G6_MATRIX_RECEIPT_CHUNK_RELOAD = 1 << 2;
    private static final int G6_MATRIX_RECEIPT_RESOURCE_RELOAD = 1 << 3;
    private static final int G6_MATRIX_RECEIPT_DAY_NIGHT = 1 << 4;
    private static final int G6_MATRIX_RECEIPT_RAIN = 1 << 5;
    private static final int G6_MATRIX_RECEIPT_STREAM = 1 << 6;
    private static final int G6_MATRIX_RECEIPT_TELEPORT = 1 << 7;
    private static final int G6_MATRIX_RECEIPT_NETHER = 1 << 8;
    private static final int G6_MATRIX_RECEIPT_ALL = (1 << 9) - 1;
    private static final int G6_MATRIX_LATENCY_NONE = 0;
    private static final int G6_MATRIX_LATENCY_BLOCK = 1;
    private static final int G6_MATRIX_LATENCY_STATIC_SOURCE = 2;
    private static final int G6_MATRIX_LATENCY_SCROLL = 3;
    private static final int G6_MATRIX_LATENCY_FULL_RESET = 4;
    private static final int G6_MATRIX_LOCAL_ENVIRONMENT = 5;
    private static final int G6_MATRIX_RECOVERY_TIMEOUT_FRAMES = 180;
    /**
     * A dimension return can finish while late chunk streaming still owns compatible C2 work.
     * The next dimension action must never sample that transient state or accept near-only
     * coverage, but it may serialize behind it for one bounded FULL_RESET-p99 window.
     */
    private static final int G6_MATRIX_PRE_ACTION_CLEAN_TIMEOUT_FRAMES = 64;
    /**
     * Harness-only all-cascade stabilization budget; the production FULL_RESET SLA is near-only.
     * Match the route's complete 260-frame gap so its final ten-frame poll can close before the
     * return teleport is evaluated in the same frame.
     */
    private static final int G6_MATRIX_TELEPORT_STABILIZATION_TIMEOUT_FRAMES = 260;
    /**
     * Cold dimension streaming is a harness convergence window, not the near-only FULL_RESET
     * SLA. Match the route's complete 470-frame gap so the final ten-frame polling boundary can
     * close an all-cascade receipt before the return action is evaluated in the same frame.
     */
    private static final int G6_MATRIX_DIMENSION_STABILIZATION_TIMEOUT_FRAMES = 470;
    private static final int G6_MATRIX_TERRAIN_RECOVERY_TIMEOUT_FRAMES = 240;
    private static final int G6_MATRIX_RELOAD_RECOVERY_GAP_FRAMES = 270;
    private static final int G6_MATRIX_STATIC_RECOVERY_GAP_FRAMES = 200;
    private static final int G6_MATRIX_SCROLL_STEP_MIN_FRAMES = 40;
    private static final int G6_MATRIX_SCROLL_STEP_MAX_FRAMES = 60;
    private static final int G6_MATRIX_SCROLL_FINAL_RECOVERY_GAP_FRAMES = 60;
    private static final int G6_MATRIX_TELEPORT_RECOVERY_GAP_FRAMES = 260;
    private static final int G6_MATRIX_RESET_RECOVERY_GAP_FRAMES = 190;
    private static final int G6_MATRIX_DIMENSION_RECOVERY_GAP_FRAMES = 470;
    private static final String BENCHMARK_PLAYER_NAME = "MetallumBench";
    private static final UUID BENCHMARK_PLAYER_UUID = UUID.fromString("b07a402a-d8ea-354f-9398-aaf208a798b9");
    private static final Pattern SAFE_ID = Pattern.compile("[a-z0-9][a-z0-9._-]*");
    private static final Pattern SHA_256 = Pattern.compile("[0-9a-f]{64}");
    private enum Stage {
        IDLE,
        PREPARE_DISPLAY,
        WAIT_ROUTE,
        RUNNING,
        STOPPING
    }

    private enum SegmentPhase {
        WARMUP,
        WAIT_MEASURE_START_CHECK,
        MEASURE,
        WAIT_MEASURE_END_CHECK,
        WAIT_REPORTS
    }

    private enum RouteCheckEvent {
        MEASURE_START,
        MEASURE_END
    }

    private enum G6MatrixServerAction {
        LAVA_APPLY,
        LAVA_REMOVE,
        DAY,
        NIGHT,
        RAIN,
        CLEAR,
        STREAM,
        TELEPORT,
        TELEPORT_RETURN,
        NETHER_ENTER,
        NETHER_RETURN
    }

    private enum WorkloadKind {
        STATIC,
        TORCH_EPOCH,
        TORCH_TOGGLE,
        L6_DYNAMIC_SHADOW,
        GI_G6_MATRIX,
        GI_VISUAL_PROBE;

        private static WorkloadKind fromEnvironment() {
            try {
                return valueOf(requiredEnv("METALLUM_BENCHMARK_ROUTE_KIND"));
            } catch (IllegalArgumentException exception) {
                throw new IllegalArgumentException(
                        "METALLUM_BENCHMARK_ROUTE_KIND must be STATIC, TORCH_EPOCH, TORCH_TOGGLE, L6_DYNAMIC_SHADOW, GI_G6_MATRIX, or GI_VISUAL_PROBE",
                        exception
                );
            }
        }
    }

    /** Exact schema-5 timeline for the production G6 live-update acceptance route. */
    private record G6MatrixConfig(
            String heldItem,
            String entityItem,
            double entityX,
            double entityY,
            double entityZ,
            int lavaX,
            int lavaY,
            int lavaZ,
            String lavaInitialBlock,
            int lavaApplyFrame,
            int lavaRemoveFrame,
            int orbitStartFrame,
            int orbitEndFrame,
            float orbitYawAmplitudeDegrees,
            float orbitPitchAmplitudeDegrees,
            int orbitPeriodFrames,
            int chunkReloadFrame,
            int resourceReloadFrame,
            int dayFrame,
            long dayTicks,
            int nightFrame,
            long nightTicks,
            int rainFrame,
            int clearFrame,
            int streamStartFrame,
            int streamStepFrames,
            int[] streamOffsets,
            int[] streamYOffsets,
            int teleportFrame,
            int teleportOffsetX,
            int teleportOffsetY,
            int teleportOffsetZ,
            int teleportReturnFrame,
            int netherEnterFrame,
            double netherX,
            double netherY,
            double netherZ,
            int netherReturnFrame
    ) {
        private static G6MatrixConfig fromEnvironment() {
            String held = requiredEnv("METALLUM_BENCHMARK_G6_MATRIX_HELD_ITEM");
            String entity = requiredEnv("METALLUM_BENCHMARK_G6_MATRIX_ENTITY_ITEM");
            String initial = requiredEnv("METALLUM_BENCHMARK_G6_MATRIX_LAVA_INITIAL_BLOCK");
            if (!"minecraft:torch".equals(held) || !"minecraft:torch".equals(entity)
                    || !"minecraft:air".equals(initial)) {
                throw new IllegalArgumentException(
                        "G6 matrix requires exact torch/torch/air source identities"
                );
            }
            int[] stream = new int[8];
            int[] streamY = new int[8];
            for (int index = 0; index < stream.length; index++) {
                stream[index] = integer("METALLUM_BENCHMARK_G6_MATRIX_STREAM_OFFSET_" + index);
                streamY[index] = integer(
                        "METALLUM_BENCHMARK_G6_MATRIX_STREAM_Y_OFFSET_" + index
                );
            }
            return new G6MatrixConfig(
                    held, entity,
                    finiteDouble("METALLUM_BENCHMARK_G6_MATRIX_ENTITY_POSITION_X"),
                    finiteDouble("METALLUM_BENCHMARK_G6_MATRIX_ENTITY_POSITION_Y"),
                    finiteDouble("METALLUM_BENCHMARK_G6_MATRIX_ENTITY_POSITION_Z"),
                    integer("METALLUM_BENCHMARK_G6_MATRIX_LAVA_POSITION_X"),
                    integer("METALLUM_BENCHMARK_G6_MATRIX_LAVA_POSITION_Y"),
                    integer("METALLUM_BENCHMARK_G6_MATRIX_LAVA_POSITION_Z"),
                    initial,
                    positiveIntStrict("METALLUM_BENCHMARK_G6_MATRIX_LAVA_APPLY_FRAME"),
                    positiveIntStrict("METALLUM_BENCHMARK_G6_MATRIX_LAVA_REMOVE_FRAME"),
                    positiveIntStrict("METALLUM_BENCHMARK_G6_MATRIX_ORBIT_START_FRAME"),
                    positiveIntStrict("METALLUM_BENCHMARK_G6_MATRIX_ORBIT_END_FRAME"),
                    positiveFiniteFloat(
                            "METALLUM_BENCHMARK_G6_MATRIX_ORBIT_YAW_AMPLITUDE_DEGREES"),
                    positiveFiniteFloat(
                            "METALLUM_BENCHMARK_G6_MATRIX_ORBIT_PITCH_AMPLITUDE_DEGREES"),
                    positiveIntStrict("METALLUM_BENCHMARK_G6_MATRIX_ORBIT_PERIOD_FRAMES"),
                    positiveIntStrict("METALLUM_BENCHMARK_G6_MATRIX_CHUNK_RELOAD_FRAME"),
                    positiveIntStrict("METALLUM_BENCHMARK_G6_MATRIX_RESOURCE_RELOAD_FRAME"),
                    positiveIntStrict("METALLUM_BENCHMARK_G6_MATRIX_DAY_FRAME"),
                    nonNegativeLong("METALLUM_BENCHMARK_G6_MATRIX_DAY_TICKS"),
                    positiveIntStrict("METALLUM_BENCHMARK_G6_MATRIX_NIGHT_FRAME"),
                    nonNegativeLong("METALLUM_BENCHMARK_G6_MATRIX_NIGHT_TICKS"),
                    positiveIntStrict("METALLUM_BENCHMARK_G6_MATRIX_RAIN_FRAME"),
                    positiveIntStrict("METALLUM_BENCHMARK_G6_MATRIX_CLEAR_FRAME"),
                    positiveIntStrict("METALLUM_BENCHMARK_G6_MATRIX_STREAM_START_FRAME"),
                    positiveIntStrict("METALLUM_BENCHMARK_G6_MATRIX_STREAM_STEP_FRAMES"),
                    stream, streamY,
                    positiveIntStrict("METALLUM_BENCHMARK_G6_MATRIX_TELEPORT_FRAME"),
                    integer("METALLUM_BENCHMARK_G6_MATRIX_TELEPORT_OFFSET_X"),
                    integer("METALLUM_BENCHMARK_G6_MATRIX_TELEPORT_OFFSET_Y"),
                    integer("METALLUM_BENCHMARK_G6_MATRIX_TELEPORT_OFFSET_Z"),
                    positiveIntStrict("METALLUM_BENCHMARK_G6_MATRIX_TELEPORT_RETURN_FRAME"),
                    positiveIntStrict("METALLUM_BENCHMARK_G6_MATRIX_NETHER_ENTER_FRAME"),
                    finiteDouble("METALLUM_BENCHMARK_G6_MATRIX_NETHER_POSITION_X"),
                    finiteDouble("METALLUM_BENCHMARK_G6_MATRIX_NETHER_POSITION_Y"),
                    finiteDouble("METALLUM_BENCHMARK_G6_MATRIX_NETHER_POSITION_Z"),
                    positiveIntStrict("METALLUM_BENCHMARK_G6_MATRIX_NETHER_RETURN_FRAME")
            );
        }

        private BlockPos lavaPosition() {
            return new BlockPos(this.lavaX, this.lavaY, this.lavaZ);
        }
    }

    private record TorchEpochConfig(
            int x,
            int y,
            int z,
            int applyAfterMeasuredFrames,
            int observationFrames,
            int removeAfterMeasuredFrames
    ) {
        private static TorchEpochConfig fromEnvironment(final WorkloadKind workloadKind) {
            String initialBlock = requiredEnv("METALLUM_BENCHMARK_TORCH_INITIAL_BLOCK");
            String supportBlock = requiredEnv("METALLUM_BENCHMARK_TORCH_SUPPORT_BLOCK");
            if (!"minecraft:air".equals(initialBlock)) {
                throw new IllegalArgumentException(
                        "METALLUM_BENCHMARK_TORCH_INITIAL_BLOCK must be minecraft:air"
                );
            }
            if (!"minecraft:grass_block".equals(supportBlock)) {
                throw new IllegalArgumentException(
                        "METALLUM_BENCHMARK_TORCH_SUPPORT_BLOCK must be minecraft:grass_block"
                );
            }
            return new TorchEpochConfig(
                    integer("METALLUM_BENCHMARK_TORCH_POSITION_X"),
                    integer("METALLUM_BENCHMARK_TORCH_POSITION_Y"),
                    integer("METALLUM_BENCHMARK_TORCH_POSITION_Z"),
                    positiveIntStrict("METALLUM_BENCHMARK_TORCH_APPLY_AFTER_MEASURED_FRAMES"),
                    positiveIntStrict("METALLUM_BENCHMARK_TORCH_OBSERVATION_FRAMES"),
                    workloadKind == WorkloadKind.TORCH_TOGGLE
                            ? positiveIntStrict("METALLUM_BENCHMARK_TORCH_REMOVE_AFTER_MEASURED_FRAMES")
                            : 0
            );
        }
        private BlockPos position() {
            return new BlockPos(this.x, this.y, this.z);
        }

        private long endMeasuredFrame() {
            return (long) this.applyAfterMeasuredFrames + this.observationFrames;
        }

        private boolean removesTorch() {
            return this.removeAfterMeasuredFrames > 0;
        }
    }

    /**
     * A non-attested visual acceptance fixture. The runner creates a disposable CoW world, and
     * this controller clears/builds the exact rig only in that clone before route readiness.
     */
    private record VisualProbeConfig(
            String rigId,
            String reflector,
            boolean sourceEnabled,
            TorchEpochConfig torchEpoch,
            int orbitStartFrame,
            int orbitEndFrame,
            double orbitTranslationRadiusBlocks,
            float orbitYawAmplitudeDegrees,
            float orbitPitchAmplitudeDegrees,
            int orbitPeriodFrames,
            int[] captureFrames
    ) {
        private static VisualProbeConfig fromEnvironment() {
            String rigId = requiredEnv("METALLUM_BENCHMARK_VISUAL_PROBE_RIG_ID");
            String reflector = optionalChoice("METALLUM_GI_VISUAL_REFLECTOR", "red", "red", "green", "black");
            boolean sourceEnabled = optionalChoice(
                    "METALLUM_GI_VISUAL_SOURCE", "on", "on", "off"
            ).equals("on");
            int[] captures = {
                    integer("METALLUM_BENCHMARK_VISUAL_PROBE_CAPTURE_FRAME_0"),
                    integer("METALLUM_BENCHMARK_VISUAL_PROBE_CAPTURE_FRAME_1"),
                    integer("METALLUM_BENCHMARK_VISUAL_PROBE_CAPTURE_FRAME_2"),
                    integer("METALLUM_BENCHMARK_VISUAL_PROBE_CAPTURE_FRAME_3"),
            };
            VisualProbeConfig config = new VisualProbeConfig(
                    rigId,
                    reflector,
                    sourceEnabled,
                    new TorchEpochConfig(
                            integer("METALLUM_BENCHMARK_VISUAL_PROBE_TORCH_POSITION_X"),
                            integer("METALLUM_BENCHMARK_VISUAL_PROBE_TORCH_POSITION_Y"),
                            integer("METALLUM_BENCHMARK_VISUAL_PROBE_TORCH_POSITION_Z"),
                            positiveIntStrict(
                                    "METALLUM_BENCHMARK_TORCH_APPLY_AFTER_MEASURED_FRAMES"),
                            positiveIntStrict(
                                    "METALLUM_BENCHMARK_TORCH_OBSERVATION_FRAMES"),
                            positiveIntStrict(
                                    "METALLUM_BENCHMARK_TORCH_REMOVE_AFTER_MEASURED_FRAMES")
                    ),
                    integer("METALLUM_BENCHMARK_VISUAL_PROBE_ORBIT_START_FRAME"),
                    integer("METALLUM_BENCHMARK_VISUAL_PROBE_ORBIT_END_FRAME"),
                    positiveFiniteDouble(
                            "METALLUM_BENCHMARK_VISUAL_PROBE_ORBIT_TRANSLATION_RADIUS_BLOCKS"),
                    positiveFiniteFloat("METALLUM_BENCHMARK_VISUAL_PROBE_ORBIT_YAW_AMPLITUDE_DEGREES"),
                    positiveFiniteFloat("METALLUM_BENCHMARK_VISUAL_PROBE_ORBIT_PITCH_AMPLITUDE_DEGREES"),
                    positiveIntStrict("METALLUM_BENCHMARK_VISUAL_PROBE_ORBIT_PERIOD_FRAMES"),
                    captures
            );
            if (!visualProbeConfigExact(config)) {
                throw new IllegalArgumentException("GI visual probe differs from the tracked red/green/black reflector and source on/off rig");
            }
            return config;
        }

        private boolean capturesFrame(final int frame) {
            for (int captureFrame : this.captureFrames) {
                if (captureFrame == frame) return true;
            }
            return false;
        }

        private int captureIndex(final int frame) {
            for (int index = 0; index < this.captureFrames.length; index++) {
                if (this.captureFrames[index] == frame) return index + 1;
            }
            return -1;
        }
    }

    private static String optionalChoice(
            final String name, final String fallback, final String... allowed
    ) {
        String value = System.getenv(name);
        if (value == null) return fallback;
        for (String candidate : allowed) {
            if (candidate.equals(value)) return value;
        }
        throw new IllegalArgumentException(name + " must be one of " + Arrays.toString(allowed));
    }

    static boolean visualProbeScheduleIsExact(
            final int torchApplyFrame,
            final int torchObservationFrames,
            final int torchRemoveFrame,
            final int orbitStartFrame,
            final int orbitEndFrame,
            final double translationRadiusBlocks,
            final float yawAmplitudeDegrees,
            final float pitchAmplitudeDegrees,
            final int orbitPeriodFrames,
            final int[] captureFrames
    ) {
        return torchApplyFrame == 300
                && torchObservationFrames == 570
                && torchRemoveFrame == 810
                && orbitStartFrame == 620
                && orbitEndFrame == 770
                && Double.compare(translationRadiusBlocks, 0.08D) == 0
                && Float.compare(yawAmplitudeDegrees, 2.0F) == 0
                && Float.compare(pitchAmplitudeDegrees, 1.0F) == 0
                && orbitPeriodFrames == 120
                && Arrays.equals(captureFrames, new int[] {570, 600, 660, 720});
    }

    private static Block registeredBenchmarkBlock(final String path) {
        Block block = BuiltInRegistries.BLOCK.getValue(Identifier.parse("minecraft:" + path));
        if (block == Blocks.AIR) {
            throw new IllegalStateException("missing tracked benchmark block: " + path);
        }
        return block;
    }

    private static Block visualProbeBlack() {
        return registeredBenchmarkBlock("black_concrete");
    }

    private static Block visualProbeRed() {
        return registeredBenchmarkBlock("red_concrete");
    }

    private static Block visualProbeGreen() {
        return registeredBenchmarkBlock("green_concrete");
    }

    private static Block visualProbeWhite() {
        return registeredBenchmarkBlock("white_concrete");
    }

    /**
     * The white receiver is shadowed from the torch by the exact direct-field rounded DDA, while
     * the red reflector remains visible to that source. Its exposed -X face then reaches the
     * receiver's visible +X face through one known-empty, axis-aligned G4 transport cell. This
     * is geometry evidence, not a claim that a captured image has been visually accepted.
     */
    static boolean visualProbeOneBouncePathIsSeparated() {
        return !visualProbeDirectDdaPathClear(82, 77, -110, 80, 75, -112)
                && visualProbeDirectDdaPathClear(84, 77, -110, 80, 75, -112)
                && visualProbeTransportRayIsExact();
    }

    /**
     * The white receiver (82,77,-110) reaches the red source (84,77,-110) on
     * (+1,0,0), k=2.  G6 evaluates incident radiance at the former, so the
     * source-to-receiver direction is the negation of this ray in Metal.
     */
    static boolean visualProbeTransportRayIsExact() {
        int receiverX = 82;
        int receiverY = 77;
        int receiverZ = -110;
        int sourceX = 84;
        int sourceY = 77;
        int sourceZ = -110;
        int dx = sourceX - receiverX;
        int dy = sourceY - receiverY;
        int dz = sourceZ - receiverZ;
        int steps = Math.max(Math.max(Math.abs(dx), Math.abs(dy)), Math.abs(dz));
        if (steps != 2 || steps > 8 || dx / steps != 1 || dy != 0 || dz != 0) {
            return false;
        }
        return visualProbeSupercoverPathClear(
                receiverX, receiverY, receiverZ, sourceX, sourceY, sourceZ
        ) && visualProbeLegacyDiagonalPathIsBlocked();
    }

    /** Regression guard: the old diagonal candidate touches the reflector through a corner. */
    static boolean visualProbeLegacyDiagonalPathIsBlocked() {
        return !visualProbeSupercoverPathClear(86, 77, -108, 82, 77, -104);
    }

    /** Mirrors {@code metallum_gi_direct_visible_to_source}: rounded points, source endpoint exempt. */
    static boolean visualProbeDirectDdaPathClear(
            final int startX, final int startY, final int startZ,
            final int sourceX, final int sourceY, final int sourceZ
    ) {
        int deltaX = sourceX - startX;
        int deltaY = sourceY - startY;
        int deltaZ = sourceZ - startZ;
        double distance = Math.sqrt(deltaX * (double) deltaX
                + deltaY * (double) deltaY + deltaZ * (double) deltaZ);
        if (!(distance > 1.0e-5D)) return true;
        int steps = (int) Math.ceil(distance);
        if (steps > 8) return false;
        int previousX = startX;
        int previousY = startY;
        int previousZ = startZ;
        for (int step = 1; step < steps; step++) {
            int x = startX + (int) Math.round(deltaX / distance * step);
            int y = startY + (int) Math.round(deltaY / distance * step);
            int z = startZ + (int) Math.round(deltaZ / distance * step);
            if (x == previousX && y == previousY && z == previousZ) continue;
            previousX = x;
            previousY = y;
            previousZ = z;
            if (visualProbeSolidCell(x, y, z)) return false;
        }
        return true;
    }

    /**
     * Exact 2-D supercover for the rig's horizontal G4 rays. At a diagonal boundary it checks
     * both tangent cells, matching the conservative voxel-transport rule rather than only the
     * baffle plane. The receiver endpoint is deliberately excluded: it is the intended hit.
     */
    static boolean visualProbeSupercoverPathClear(
            final int sourceX, final int sourceY, final int sourceZ,
            final int targetX, final int targetY, final int targetZ
    ) {
        if (sourceY != targetY) return false;
        int dx = targetX - sourceX;
        int dz = targetZ - sourceZ;
        int steps = Math.max(Math.abs(dx), Math.abs(dz));
        if (steps <= 0 || steps > 8
                || (Math.abs(dx) != 0 && Math.abs(dx) != steps)
                || (Math.abs(dz) != 0 && Math.abs(dz) != steps)) return false;
        int stepX = Integer.compare(dx, 0);
        int stepZ = Integer.compare(dz, 0);
        int x = sourceX;
        int z = sourceZ;
        for (int step = 1; step < steps; step++) {
            int nextX = x + stepX;
            int nextZ = z + stepZ;
            if (stepX != 0 && stepZ != 0
                    && (visualProbeSolidCell(nextX, sourceY, z)
                    || visualProbeSolidCell(x, sourceY, nextZ))) {
                return false;
            }
            if (visualProbeSolidCell(nextX, sourceY, nextZ)) return false;
            x = nextX;
            z = nextZ;
        }
        return true;
    }

    private static boolean visualProbeSolidCell(final int x, final int y, final int z) {
        boolean enclosure = y == 74 || y == 82
                || (y >= 75 && y <= 81
                && (x == VISUAL_PROBE_MIN_X || x == VISUAL_PROBE_MAX_X
                || z == VISUAL_PROBE_MIN_Z || z == VISUAL_PROBE_MAX_Z));
        boolean baffle = x == 81 && y == 76 && z == -111;
        boolean reflector = x == 84 && y >= 75 && y <= 80 && z >= -114 && z <= -106;
        boolean receiver = x == 82 && y >= 75 && y <= 80 && z == -110;
        return enclosure || baffle || reflector || receiver;
    }

    private static boolean visualProbeConfigExact(final VisualProbeConfig config) {
        return config != null
                && "red-reflector-occluded-v1".equals(config.rigId())
                && ("red".equals(config.reflector())
                || "green".equals(config.reflector())
                || "black".equals(config.reflector()))
                && config.torchEpoch().x() == 80
                && config.torchEpoch().y() == 75
                && config.torchEpoch().z() == -112
                && config.torchEpoch().applyAfterMeasuredFrames() == 300
                && visualProbeScheduleIsExact(
                        config.torchEpoch().applyAfterMeasuredFrames(),
                        config.torchEpoch().observationFrames(),
                        config.torchEpoch().removeAfterMeasuredFrames(),
                        config.orbitStartFrame(),
                        config.orbitEndFrame(),
                        config.orbitTranslationRadiusBlocks(),
                        config.orbitYawAmplitudeDegrees(),
                        config.orbitPitchAmplitudeDegrees(),
                        config.orbitPeriodFrames(),
                        config.captureFrames()
                )
                && visualProbeOneBouncePathIsSeparated();
    }

    private boolean giQualityStaticRoute() {
        if (this.route == null) return false;
        return switch (this.route.routeId()) {
            case "gi-quality-overworld-v1", "gi-quality-cave-v1", "gi-quality-nether-v1" -> true;
            default -> false;
        };
    }

    /** Benchmark-only motion fixture exercising the production held/entity extraction paths. */
    private record L6DynamicShadowConfig(
            double orbitRadius,
            float orbitYawAmplitudeDegrees,
            float orbitPitchAmplitudeDegrees,
            int orbitPeriodFrames,
            int probeCount,
            double probeOriginX,
            double probeOriginY,
            double probeOriginZ,
            double probeRadius,
            double probeVerticalAmplitude,
            int probePeriodFrames
    ) {
        private static L6DynamicShadowConfig fromEnvironment() {
            if (!"minecraft:torch".equals(requiredEnv("METALLUM_BENCHMARK_L6_HELD_ITEM"))) {
                throw new IllegalArgumentException("METALLUM_BENCHMARK_L6_HELD_ITEM must be minecraft:torch");
            }
            int probeCount = positiveIntStrict("METALLUM_BENCHMARK_L6_PROBE_COUNT");
            if (probeCount != 4) {
                throw new IllegalArgumentException("METALLUM_BENCHMARK_L6_PROBE_COUNT must be exactly 4");
            }
            int orbitPeriod = positiveIntStrict("METALLUM_BENCHMARK_L6_ORBIT_PERIOD_FRAMES");
            int probePeriod = positiveIntStrict("METALLUM_BENCHMARK_L6_PROBE_PERIOD_FRAMES");
            if (orbitPeriod < 60 || orbitPeriod % 60 != 0
                    || probePeriod < 60 || probePeriod % 60 != 0) {
                throw new IllegalArgumentException("L6 motion periods must be 60-frame multiples");
            }
            float yawAmplitude = positiveFiniteFloat(
                    "METALLUM_BENCHMARK_L6_ORBIT_YAW_AMPLITUDE_DEGREES"
            );
            float pitchAmplitude = positiveFiniteFloat(
                    "METALLUM_BENCHMARK_L6_ORBIT_PITCH_AMPLITUDE_DEGREES"
            );
            if (yawAmplitude > 45.0F || pitchAmplitude > 30.0F) {
                throw new IllegalArgumentException("L6 camera orbit exceeds its route bounds");
            }
            return new L6DynamicShadowConfig(
                    positiveFiniteDouble("METALLUM_BENCHMARK_L6_ORBIT_RADIUS"),
                    yawAmplitude,
                    pitchAmplitude,
                    orbitPeriod,
                    probeCount,
                    finiteDouble("METALLUM_BENCHMARK_L6_PROBE_ORIGIN_X"),
                    finiteDouble("METALLUM_BENCHMARK_L6_PROBE_ORIGIN_Y"),
                    finiteDouble("METALLUM_BENCHMARK_L6_PROBE_ORIGIN_Z"),
                    positiveFiniteDouble("METALLUM_BENCHMARK_L6_PROBE_RADIUS"),
                    positiveFiniteDouble("METALLUM_BENCHMARK_L6_PROBE_VERTICAL_AMPLITUDE"),
                    probePeriod
            );
        }
    }

    private record RouteConfig(
            String routeId,
            String routeSha256,
            String fixtureId,
            String fixtureSha256,
            String playerName,
            UUID playerUuid,
            ResourceKey<Level> dimension,
            String dimensionName,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            long clockTicks,
            int clearWeatherTicks,
            String weatherMode,
            boolean simulationFrozen,
            int stableFrames,
            int timeoutFrames,
            double positionEpsilon,
            float angleEpsilon,
            WorkloadKind workloadKind,
            TorchEpochConfig torchEpoch,
            L6DynamicShadowConfig l6DynamicShadow,
            G6MatrixConfig g6Matrix,
            VisualProbeConfig visualProbe
    ) {
        private static RouteConfig fromEnvironment() {
            String routeId = requiredMatching("METALLUM_BENCHMARK_ROUTE_ID", SAFE_ID);
            String routeSha256 = requiredMatching("METALLUM_BENCHMARK_ROUTE_SHA256", SHA_256);
            String fixtureId = requiredMatching("METALLUM_BENCHMARK_FIXTURE_ID", SAFE_ID);
            String fixtureSha256 = requiredMatching("METALLUM_BENCHMARK_FIXTURE_SHA256", SHA_256);
            String playerName = requiredEnv("METALLUM_BENCHMARK_PLAYER_NAME");
            UUID playerUuid = UUID.fromString(requiredEnv("METALLUM_BENCHMARK_PLAYER_UUID"));
            if (!BENCHMARK_PLAYER_NAME.equals(playerName) || !BENCHMARK_PLAYER_UUID.equals(playerUuid)) {
                throw new IllegalArgumentException("benchmark route player identity is not the fixed MetallumBench identity");
            }

            String dimensionName = requiredEnv("METALLUM_BENCHMARK_DIMENSION");
            ResourceKey<Level> dimension = ResourceKey.create(
                    Registries.DIMENSION,
                    Identifier.parse(dimensionName)
            );
            double x = finiteDouble("METALLUM_BENCHMARK_POSITION_X");
            double y = finiteDouble("METALLUM_BENCHMARK_POSITION_Y");
            double z = finiteDouble("METALLUM_BENCHMARK_POSITION_Z");
            float yaw = finiteFloat("METALLUM_BENCHMARK_YAW");
            float pitch = finiteFloat("METALLUM_BENCHMARK_PITCH");
            if (pitch < -90.0f || pitch > 90.0f) {
                throw new IllegalArgumentException("METALLUM_BENCHMARK_PITCH must be between -90 and 90");
            }

            long clockTicks = nonNegativeLong("METALLUM_BENCHMARK_CLOCK_TICKS");
            int clearWeatherTicks = positiveIntStrict("METALLUM_BENCHMARK_CLEAR_WEATHER_TICKS");
            String weatherMode = System.getenv("METALLUM_BENCHMARK_WEATHER_MODE");
            if (weatherMode == null || weatherMode.isEmpty()) {
                weatherMode = "clear";
            }
            boolean simulationFrozen = "1".equals(requiredEnv("METALLUM_BENCHMARK_SIMULATION_FROZEN"));
            if (!simulationFrozen) {
                throw new IllegalArgumentException("benchmark route requires frozen simulation ticks");
            }
            int stableFrames = positiveIntStrict("METALLUM_BENCHMARK_ROUTE_STABLE_FRAMES");
            int timeoutFrames = positiveIntStrict("METALLUM_BENCHMARK_ROUTE_TIMEOUT_FRAMES");
            if (timeoutFrames <= stableFrames) {
                throw new IllegalArgumentException("route timeout must exceed stable frame count");
            }
            double positionEpsilon = positiveFiniteDouble("METALLUM_BENCHMARK_POSITION_EPSILON");
            float angleEpsilon = positiveFiniteFloat("METALLUM_BENCHMARK_ANGLE_EPSILON");
            WorkloadKind workloadKind = WorkloadKind.fromEnvironment();
            TorchEpochConfig torchEpoch = workloadKind == WorkloadKind.TORCH_EPOCH
                    || workloadKind == WorkloadKind.TORCH_TOGGLE
                    ? TorchEpochConfig.fromEnvironment(workloadKind)
                    : null;
            L6DynamicShadowConfig l6DynamicShadow = workloadKind == WorkloadKind.L6_DYNAMIC_SHADOW
                    ? L6DynamicShadowConfig.fromEnvironment()
                    : null;
            G6MatrixConfig g6Matrix = workloadKind == WorkloadKind.GI_G6_MATRIX
                    ? G6MatrixConfig.fromEnvironment()
                    : null;
            VisualProbeConfig visualProbe = workloadKind == WorkloadKind.GI_VISUAL_PROBE
                    ? VisualProbeConfig.fromEnvironment()
                    : null;
            if (visualProbe != null) {
                torchEpoch = visualProbe.torchEpoch();
            }
            return new RouteConfig(
                    routeId,
                    routeSha256,
                    fixtureId,
                    fixtureSha256,
                    playerName,
                    playerUuid,
                    dimension,
                    dimensionName,
                    x,
                    y,
                    z,
                    yaw,
                    pitch,
                    clockTicks,
                    clearWeatherTicks,
                    weatherMode,
                    simulationFrozen,
                    stableFrames,
                    timeoutFrames,
                    positionEpsilon,
                    angleEpsilon,
                    workloadKind,
                    torchEpoch,
                    l6DynamicShadow,
                    g6Matrix,
                    visualProbe
            );
        }
    }

    private final String monitorName;
    private final int targetWidth;
    private final int targetHeight;
    private final int warmupFrames;
    private final int measureFrames;
    private int expectedMaxFps;
    private final int expectedRenderDistance;
    private final int expectedSimulationDistance;
    private final int expectedParticles;
    private final int expectedMipmapLevels;
    private final int expectedBiomeBlendRadius;
    private final int expectedCloudRange;
    private final int expectedConfiguredGuiScale;
    private final double expectedEntityDistanceScaling;
    private final String expectedGraphicsPreset;
    private final String expectedCloudsMode;
    private final boolean expectedAmbientOcclusion;
    private final List<String> expectedResourcePackIds;
    private final boolean expectedVsync;
    private final boolean fiValidationRequired;
    private final boolean fiOverlayRequested;
    private final FrameInterpolationMeasurement fiMeasurement;
    private final BenchmarkDisplay display;
    private final BenchmarkLightingAdmission.RequiredModel expectedLightingModel;
    private final boolean captureScreenshots;
    private final List<BenchmarkScalingMode> sequence;
    private final List<Integer> sourceCapSequence;
    private final int sourceCapPhaseFrames;
    private final RouteConfig route;
    private final String configurationError;
    private final BenchmarkMeasurementTimingBoundary measurementTimingBoundary =
            new BenchmarkMeasurementTimingBoundary();

    private Stage stage = Stage.IDLE;
    private int stageFrames;
    private int segmentIndex;
    private int segmentFrame;
    private int measuredFrames;
    private int consecutiveRejectedSourceFrames;
    private final long[] measurementSourceDispositions =
            new long[SourcePresentationDisposition.values().length];
    private final long[] measurementSourcePreparationStatuses =
            new long[FrameInterpolationCommitBoundary.Status.values().length];
    private final long[] sourceCapPhaseDispositionStart =
            new long[SourcePresentationDisposition.values().length];
    private final long[] sourceCapPhasePreparationStart =
            new long[FrameInterpolationCommitBoundary.Status.values().length];
    private final long[] sourceCapPhaseCounterStart =
            new long[FI_SOURCE_CAP_PHASE_COUNTERS.length];
    private int sourceCapSequenceIndex;
    private int sourceCapPhaseStartFrame;
    private long sourceCapPhaseStartMonotonicNanos;
    private SegmentPhase segmentPhase = SegmentPhase.WARMUP;
    private RouteCheckEvent boundaryCheckEvent;
    private int boundaryCheckFrames;
    private int reportWaitFrames;
    private long reportWaitStartedNanos;
    private long boundaryCheckToken;
    private boolean advancedAdmissionLogged;
    private boolean advancedTelemetryRequalificationPending;
    private boolean advancedTelemetryRequalificationCompleted;
    private boolean advancedTelemetryRequalificationWaitLogged;
    private int advancedTelemetryRequalificationSourceFrames;
    private int advancedTelemetryRequalificationCycles;
    private long advancedTelemetryRequalificationStartedNanos;
    private Optional<VideoMode> originalFullscreenMode = Optional.empty();
    private CameraType originalCameraType;
    private Entity originalCameraEntity;
    private boolean routeClientStateApplied;
    private final AtomicBoolean routeServerTaskPending = new AtomicBoolean();
    private boolean routeApplyRequested;
    private boolean routeApplyLogged;
    private long denseCaveTerrainWaitStartedNanos;
    private boolean routeServerTicksFrozenLogged;
    private long routeApplyToken;
    private long nextRouteServerToken;
    private volatile long completedRouteServerToken;
    private volatile String routeServerMismatch;
    private volatile String routeServerFailure;
    private volatile boolean routeServerTicksFrozen;
    private int routeServerCheckCountdown;
    private int routeStableFrames;
    private int netherLoadedColumns;
    private int netherExpectedColumns;
    private int g4SourceReceiptFrames;
    private boolean g4ModePreapplied;
    private final AtomicBoolean torchEpochServerTaskPending = new AtomicBoolean();
    private boolean torchEpochRequested;
    private boolean torchEpochAppliedLogged;
    private boolean torchEpochRemovalRequested;
    private boolean torchEpochRemovedLogged;
    private boolean torchEpochFinished;
    private long torchEpochToken;
    private long torchEpochRemovalToken;
    private long nextTorchEpochToken;
    private volatile long completedTorchEpochToken;
    private volatile String torchEpochFailure;
    private int torchEpochAppliedMeasuredFrame = -1;
    private int torchEpochRemovedMeasuredFrame = -1;
    private int visualProbeReadyMeasuredFrame = -1;
    private int visualProbeCpuCoverageWaitStartedMeasuredFrame = -1;
    private int visualProbeGpuFieldProbeRequestedMeasuredFrame = -1;
    private int visualProbeGpuFieldProbeDeadlineMeasuredFrame = -1;
    private int visualProbeGpuFieldProbeAttempts;
    private boolean visualProbeGpuFieldProbeCompleted;
    private int visualProbeGpuDirectProbeRequestedMeasuredFrame = -1;
    private int visualProbeGpuDirectProbeDeadlineMeasuredFrame = -1;
    private int visualProbeGpuDirectProbeAttempts;
    private boolean visualProbeGpuDirectProbeCompleted;
    private float visualProbeReflectorAlbedoRed = Float.NaN;
    private float visualProbeReflectorAlbedoGreen = Float.NaN;
    private float visualProbeReflectorAlbedoBlue = Float.NaN;
    private float visualProbeIncidentRed = Float.NaN;
    private float visualProbeIncidentGreen = Float.NaN;
    private float visualProbeIncidentBlue = Float.NaN;
    private long visualProbePreTorchFieldGeneration = -1L;
    private long visualProbePreTorchSourceTick = -1L;
    private long visualProbeMotionBaselineBindings = -1L;
    private long visualProbeMotionBaselineZeroBindings = -1L;
    private long visualProbeMotionBaselineFieldBindings = -1L;
    private boolean visualProbeMotionCompleted;
    private int visualProbePreparedPoseFrame = -1;
    private double visualProbePreparedPoseX;
    private double visualProbePreparedPoseY;
    private double visualProbePreparedPoseZ;
    private float visualProbePreparedPoseYaw;
    private float visualProbePreparedPosePitch;
    private GiVisualImageProbe visualImageProbe;
    private int visualImageProbeCaptureCount;
    private boolean visualImageProbeArtifactsValidated;
    private Path visualImageProbeDirectory;
    private final String[] visualImageProbeLabels = new String[4];
    private boolean visualProbeVideoResolved;
    private boolean visualProbeVideoEnabled;
    private int visualProbeVideoCaptureCount;
    private int visualProbeVideoSkippedPending;
    private int visualProbeVideoSkippedFixedCapture;
    private final int[] visualProbeVideoFrames = new int[VISUAL_PROBE_VIDEO_MAX_SCHEDULED_FRAMES];
    private final String[] visualProbeVideoLabels = new String[VISUAL_PROBE_VIDEO_MAX_SCHEDULED_FRAMES];
    private final AdvancedLight[] visualProbeStaticSourceScratch =
            new AdvancedLight[GiDirectSourceLayout.MAX_STATIC_SOURCES_PER_BRICK];
    private final AtomicBoolean survivalGuardTaskPending = new AtomicBoolean();
    private UUID guardedPlayerId;
    private volatile boolean survivalGuardApplied;
    private volatile String survivalGuardFailure;
    private boolean originalInvulnerable;
    private float originalHealth;
    private int originalFoodLevel;
    private float originalSaturation;
    private boolean originalClientStateCaptured;
    private boolean l6DynamicReady;
    private int l6MotionFrame;
    private ItemStack l6OriginalMainHand = ItemStack.EMPTY;
    private boolean l6OriginalMainHandCaptured;
    private final List<ItemEntity> l6ProbeEntities = new ArrayList<>();
    private boolean g6MatrixReady;
    private int g6MatrixReceiptMask;
    private long g6MatrixOrbitFieldGeneration = -1L;
    private long g6MatrixOrbitBlockSamples = -1L;
    private long g6MatrixOrbitStaticSourceSamples = -1L;
    private long g6MatrixOrbitScrollSamples = -1L;
    private long g6MatrixOrbitFullResetSamples = -1L;
    private boolean g6MatrixOrbitStarted;
    private final AtomicBoolean g6MatrixServerTaskPending = new AtomicBoolean();
    private volatile G6MatrixServerAction g6MatrixCompletedServerAction;
    private volatile String g6MatrixServerFailure;
    private G6MatrixServerAction g6MatrixAwaitingClientAction;
    private int g6MatrixActiveRequestedFrame;
    private int g6MatrixStreamIndex = -1;
    private int g6MatrixStreamTargetOffset;
    private int g6MatrixStreamTargetYOffset;
    private CompletableFuture<Void> g6MatrixResourceReload;
    private long g6ReloadAwaitingGeneration = -1L;
    private boolean g6MatrixChunkReloadRequested;
    private boolean g6MatrixResourceReloadRequested;
    private String g6MatrixAwaitingRecovery;
    private long g6MatrixRecoveryFieldGeneration = -1L;
    private long g6MatrixRecoverySampleCount = -1L;
    private int g6MatrixRecoveryLatencyClass = G6_MATRIX_LATENCY_NONE;
    private boolean g6MatrixRecoveryActionVisible;
    private boolean g6MatrixRecoveryRequiresTerrainBinding;
    private long g6MatrixRecoveryTerrainSubmit = -1L;
    private long g6MatrixRecoveryTerrainDeviceGeneration = -1L;
    private long g6MatrixRecoveryTerrainFieldGeneration = -1L;
    private long g6MatrixRecoveryTerrainSourceTick = -1L;
    private int g6MatrixRecoveryReceiptBit;
    private int g6MatrixRecoveryRequestedFrame;
    private int g6MatrixRecoveryDeadline;
    private long g6MatrixMeasurementAccountedBytes = -1L;
    private volatile boolean g6MatrixNetherPrepared;
    private boolean g6MatrixNetherChunkForcedByBenchmark;
    private int g6MatrixNetherChunkX;
    private int g6MatrixNetherChunkZ;
    private boolean g6MatrixFinalValidated;
    private boolean armed;
    private boolean resolutionOverlayOverridden;
    private boolean originalResolutionOverlayEnabled;


    public MetalFxBenchmarkController() {
        String error = null;
        RouteConfig parsedRoute = null;
        int parsedMaxFps = -1;
        int parsedRenderDistance = -1;
        int parsedSimulationDistance = -1;
        int parsedParticles = -1;
        int parsedMipmapLevels = -1;
        int parsedBiomeBlendRadius = -1;
        int parsedCloudRange = -1;
        int parsedConfiguredGuiScale = -1;
        double parsedEntityDistanceScaling = -1.0;
        String parsedGraphicsPreset = "";
        String parsedCloudsMode = "";
        boolean parsedAmbientOcclusion = false;
        List<String> parsedResourcePackIds = List.of();
        boolean parsedExpectedVsync = false;
        boolean parsedFiValidationRequired = "1".equals(System.getenv("METALLUM_BENCHMARK_FI_REQUIRED"));
        boolean parsedFiOverlayRequested = false;
        int parsedFiMinimumGenerated = 0;
        BenchmarkLightingAdmission.RequiredModel parsedExpectedLighting = parsedFiValidationRequired
                ? BenchmarkLightingAdmission.RequiredModel.VANILLA
                : BenchmarkLightingAdmission.RequiredModel.ADVANCED;
        try {
            parsedRoute = RouteConfig.fromEnvironment();
            parsedMaxFps = positiveIntStrict("METALLUM_BENCHMARK_MAX_FPS");
            parsedRenderDistance = positiveIntStrict("METALLUM_BENCHMARK_RENDER_DISTANCE");
            parsedSimulationDistance = positiveIntStrict("METALLUM_BENCHMARK_SIMULATION_DISTANCE");
            parsedParticles = nonNegativeIntStrict("METALLUM_BENCHMARK_PARTICLES");
            parsedMipmapLevels = nonNegativeIntStrict("METALLUM_BENCHMARK_MIPMAP_LEVELS");
            parsedBiomeBlendRadius = nonNegativeIntStrict("METALLUM_BENCHMARK_BIOME_BLEND_RADIUS");
            parsedCloudRange = nonNegativeIntStrict("METALLUM_BENCHMARK_CLOUD_RANGE");
            parsedConfiguredGuiScale = nonNegativeIntStrict("METALLUM_BENCHMARK_CONFIGURED_GUI_SCALE");
            parsedEntityDistanceScaling = positiveFiniteDouble(
                    "METALLUM_BENCHMARK_ENTITY_DISTANCE_SCALING"
            );
            parsedGraphicsPreset = requiredEnv("METALLUM_BENCHMARK_GRAPHICS_PRESET");
            parsedCloudsMode = requiredEnv("METALLUM_BENCHMARK_CLOUDS_MODE");
            parsedAmbientOcclusion = requiredBoolean("METALLUM_BENCHMARK_AO");
            parsedResourcePackIds = requiredCsv("METALLUM_BENCHMARK_ACTIVE_RESOURCE_PACKS");
            parsedExpectedVsync = optionalBoolean("METALLUM_BENCHMARK_EXPECTED_VSYNC", false);
            parsedExpectedLighting = BenchmarkLightingAdmission.RequiredModel.parse(
                    requiredEnv("METALLUM_BENCHMARK_EXPECTED_LIGHTING_MODEL")
            );
            if (parsedFiValidationRequired) {
                parsedFiOverlayRequested = optionalBoolean(
                        "METALLUM_BENCHMARK_FI_OVERLAY",
                        false
                );
                parsedFiMinimumGenerated = positiveIntStrict("METALLUM_BENCHMARK_FI_MIN_GENERATED");
            }
        } catch (RuntimeException exception) {
            error = "invalid deterministic benchmark configuration: " + exception.getMessage();
        }
        this.monitorName = env("METALLUM_BENCHMARK_MONITOR", "Built-in Retina Display");
        this.targetWidth = positiveInt("METALLUM_BENCHMARK_WIDTH", 3024);
        this.targetHeight = positiveInt("METALLUM_BENCHMARK_HEIGHT", 1964);
        this.warmupFrames = positiveInt("METALLUM_BENCHMARK_WARMUP_FRAMES", 1800);
        this.measureFrames = positiveInt("METALLUM_BENCHMARK_MEASURE_FRAMES", 3000);
        this.expectedMaxFps = parsedMaxFps;
        this.expectedRenderDistance = parsedRenderDistance;
        this.expectedSimulationDistance = parsedSimulationDistance;
        this.expectedParticles = parsedParticles;
        this.expectedMipmapLevels = parsedMipmapLevels;
        this.expectedBiomeBlendRadius = parsedBiomeBlendRadius;
        this.expectedCloudRange = parsedCloudRange;
        this.expectedConfiguredGuiScale = parsedConfiguredGuiScale;
        this.expectedEntityDistanceScaling = parsedEntityDistanceScaling;
        this.expectedGraphicsPreset = parsedGraphicsPreset;
        this.expectedCloudsMode = parsedCloudsMode;
        this.expectedAmbientOcclusion = parsedAmbientOcclusion;
        this.expectedResourcePackIds = parsedResourcePackIds;
        this.expectedVsync = parsedExpectedVsync;
        this.fiValidationRequired = parsedFiValidationRequired;
        this.fiOverlayRequested = parsedFiOverlayRequested;
        this.expectedLightingModel = parsedExpectedLighting;
        this.display = new BenchmarkDisplay(this.monitorName, this.targetWidth, this.targetHeight);
        this.captureScreenshots = "1".equals(System.getenv("METALLUM_BENCHMARK_SCREENSHOTS"));
        boolean diagnosticOnly = this.captureScreenshots
                && "1".equals(System.getenv("METALLUM_BENCHMARK_FI_CADENCE_DIAGNOSTIC_ONLY"));

        List<BenchmarkScalingMode> parsed = new ArrayList<>();
        try {
            for (String value : env("METALLUM_BENCHMARK_SEQUENCE", "OFF").split(",")) {
                parsed.add(BenchmarkScalingMode.parse(value));
            }
            if (parsed.isEmpty()) {
                error = "benchmark sequence is empty";
            }
        } catch (IllegalArgumentException exception) {
            if (error == null) {
                error = "invalid METALLUM_BENCHMARK_SEQUENCE";
            }
        }
        List<Integer> parsedSourceCapSequence = new ArrayList<>();
        int parsedSourceCapPhaseFrames = SOURCE_CAP_PHASE_FRAMES;
        try {
            String sourceCapSequenceValue = env("METALLUM_BENCHMARK_SOURCE_CAP_SEQUENCE", "");
            if (!sourceCapSequenceValue.isBlank()) {
                String phaseFramesValue = env("METALLUM_BENCHMARK_SOURCE_CAP_PHASE_FRAMES",
                        Integer.toString(SOURCE_CAP_PHASE_FRAMES));
                parsedSourceCapPhaseFrames = Integer.parseInt(phaseFramesValue);
                if (parsedSourceCapPhaseFrames != SOURCE_CAP_PHASE_FRAMES) {
                    throw new IllegalArgumentException("source-cap phases must be exactly 300 frames");
                }
                String[] caps = sourceCapSequenceValue.split(",", -1);
                if (caps.length < 2 || caps.length > 8) {
                    throw new IllegalArgumentException("source-cap sequence must contain 2..8 caps");
                }
                for (String capValue : caps) {
                    if (capValue.isEmpty() || !capValue.chars().allMatch(Character::isDigit)) {
                        throw new IllegalArgumentException("source-cap values must be decimal integers");
                    }
                    int cap = Integer.parseInt(capValue);
                    if (cap < 30 || cap > 120) {
                        throw new IllegalArgumentException("source-cap values must be 30..120 FPS");
                    }
                    parsedSourceCapSequence.add(cap);
                }
                if (parsedMaxFps != parsedSourceCapSequence.get(0)) {
                    throw new IllegalArgumentException("initial source-cap must match the temporary settings profile");
                }
                if (this.measureFrames != parsedSourceCapSequence.size() * parsedSourceCapPhaseFrames) {
                    throw new IllegalArgumentException("measurement length must equal 300 frames per source-cap phase");
                }
                boolean spatialFiSequence = parsed.contains(BenchmarkScalingMode.SPATIAL_FI)
                        && parsedFiValidationRequired;
                // The guarded runner only emits this generated settings ID
                // after validating fixed Spatial PERFORMANCE mode and FI-off.
                boolean noFiSpatialControlSequence = !parsedFiValidationRequired
                        && env("METALLUM_BENCHMARK_SETTINGS_ID", "")
                                .startsWith("fi-hdr-spatial-fixed-half-no-fi-cap-");
                if (!spatialFiSequence && !noFiSpatialControlSequence) {
                    throw new IllegalArgumentException(
                            "source-cap sequence requires Spatial FI validation or the fixed no-FI Spatial control profile"
                    );
                }
            }
        } catch (RuntimeException exception) {
            if (error == null) {
                error = "invalid source-cap sequence: " + exception.getMessage();
            }
            parsedSourceCapSequence.clear();
        }
        this.sourceCapSequence = List.copyOf(parsedSourceCapSequence);
        this.sourceCapPhaseFrames = parsedSourceCapPhaseFrames;
        this.fiMeasurement = new FrameInterpolationMeasurement(diagnosticOnly, parsedFiMinimumGenerated,
                this.measureFrames, this.sourceCapSequence, this.sourceCapPhaseFrames);
        if (error == null
                && (parsed.contains(BenchmarkScalingMode.SPATIAL)
                        || parsed.contains(BenchmarkScalingMode.SPATIAL_FI))
                && this.nightStability == null) {
            error = "SPATIAL benchmark mode requires METALLUM_NIGHT_STABILITY=1 diagnostic";
        }
        if (error == null && GiTransportRuntime.isPopulationRequested()
                && !isFrozenG4Sequence(parsed)) {
            error = "G4 requires exactly one frozen OFF benchmark segment";
        }
        if (error == null && parsedRoute != null && parsedRoute.torchEpoch() != null) {
            TorchEpochConfig torchEpoch = parsedRoute.torchEpoch();
            boolean visualProbe = parsedRoute.visualProbe() != null;
            if (parsed.size() != 1) {
                error = "TORCH_EPOCH requires exactly one benchmark segment";
            } else if (Math.floorMod(torchEpoch.x(), 16) != 0
                    || Math.floorMod(torchEpoch.z(), 16) != 0) {
                error = "TORCH_EPOCH must run on an x/z section boundary";
            } else if (!visualProbe && (torchEpoch.applyAfterMeasuredFrames() != 300
                    || torchEpoch.observationFrames() != 300)) {
                error = "TORCH_EPOCH requires a 300-frame baseline and observation window";
            } else if (!visualProbe && torchEpoch.removesTorch()
                    && torchEpoch.removeAfterMeasuredFrames() != 450) {
                error = "TORCH_TOGGLE must remove the torch after exactly 450 measured frames";
            } else if (torchEpoch.removesTorch()
                    && (torchEpoch.removeAfterMeasuredFrames() <= torchEpoch.applyAfterMeasuredFrames()
                    || torchEpoch.removeAfterMeasuredFrames() >= torchEpoch.endMeasuredFrame())) {
                error = "TORCH_TOGGLE removal must lie strictly inside the observation window";
            } else if (torchEpoch.endMeasuredFrame() >= this.measureFrames) {
                error = "TORCH_EPOCH must end before the measurement segment ends";
            }
        }
        if (error == null && parsedRoute != null && parsedRoute.g6Matrix() != null) {
            G6MatrixConfig matrix = parsedRoute.g6Matrix();
            long streamEndFrame = (long) matrix.streamStartFrame()
                    + (long) (matrix.streamOffsets().length - 1) * matrix.streamStepFrames();
            boolean ordered = matrix.orbitStartFrame() < matrix.orbitEndFrame()
                    && matrix.orbitEndFrame() < matrix.lavaApplyFrame()
                    && matrix.lavaApplyFrame() < matrix.lavaRemoveFrame()
                    && matrix.lavaRemoveFrame() < matrix.chunkReloadFrame()
                    && matrix.chunkReloadFrame() < matrix.resourceReloadFrame()
                    && matrix.resourceReloadFrame() < matrix.dayFrame()
                    && matrix.dayFrame() < matrix.nightFrame()
                    && matrix.nightFrame() < matrix.rainFrame()
                    && matrix.rainFrame() < matrix.clearFrame()
                    && matrix.clearFrame() < matrix.streamStartFrame()
                    && streamEndFrame < matrix.teleportFrame()
                    && matrix.teleportFrame() < matrix.teleportReturnFrame()
                    && matrix.teleportReturnFrame() < matrix.netherEnterFrame()
                    && matrix.netherEnterFrame() < matrix.netherReturnFrame();
            boolean recoveryWindows = g6MatrixRecoveryWindowsSufficient(
                    matrix.chunkReloadFrame(), matrix.resourceReloadFrame(),
                    matrix.dayFrame(), matrix.nightFrame(), matrix.rainFrame(),
                    matrix.clearFrame(), matrix.streamStartFrame(),
                    matrix.teleportFrame(), matrix.teleportReturnFrame(),
                    matrix.netherEnterFrame(), matrix.netherReturnFrame(), this.measureFrames
            );
            boolean scrollWindows = g6MatrixScrollWindowsSufficient(
                    matrix.streamStartFrame(), matrix.streamStepFrames(),
                    matrix.streamOffsets().length, matrix.teleportFrame()
            );
            if (parsed.size() != 1) {
                error = "GI_G6_MATRIX requires exactly one benchmark segment";
            } else if (!ordered
                    || matrix.streamYOffsets().length != matrix.streamOffsets().length
                    || matrix.streamOffsets()[matrix.streamOffsets().length - 1] != 0
                    || matrix.streamYOffsets()[matrix.streamYOffsets().length - 1] != 0
                    || (matrix.orbitEndFrame() - matrix.orbitStartFrame())
                    % matrix.orbitPeriodFrames() != 0) {
                error = "GI_G6_MATRIX event schedule is not exact, ordered, and recoverable";
            } else if (!recoveryWindows) {
                error = "GI_G6_MATRIX recovery gaps are below the exact 270/200/260/190/470-frame floors";
            } else if (!scrollWindows) {
                error = "GI_G6_MATRIX scroll cadence/recovery is below the exact 40/60-frame floors";
            }
        }
        if (error == null && parsedRoute != null && parsedRoute.visualProbe() != null) {
            VisualProbeConfig probe = parsedRoute.visualProbe();
            if (parsed.size() != 1
                    || !visualProbeConfigExact(probe)
                    || probe.orbitEndFrame() >= this.measureFrames
                    || probe.torchEpoch().endMeasuredFrame() >= this.measureFrames) {
                error = "GI visual probe requires its exact single-segment schedule before measurement end";
            }
        }
        this.sequence = List.copyOf(parsed);
        this.route = parsedRoute;
        this.configurationError = error;
    }

    public void arm() {
        if (this.armed) {
            return;
        }
        this.armed = true;
        if (this.fiValidationRequired && this.fiOverlayRequested) {
            this.originalResolutionOverlayEnabled = MetalFxUpscaling.isResolutionOverlayEnabled();
            MetalFxUpscaling.setResolutionOverlayEnabled(true);
            this.resolutionOverlayOverridden = true;
        }
        this.stage = Stage.PREPARE_DISPLAY;
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=ARMED scope={} target={}x{} warmup={} measure={} sequence={} route={}",
                this.monitorName,
                this.targetWidth,
                this.targetHeight,
                this.warmupFrames,
                this.measureFrames,
                this.sequence,
                this.route == null ? "invalid" : this.route.routeId()
        );
    }

    public void driveWindow(final Minecraft minecraft) {
        if (!this.armed || this.stage == Stage.IDLE || this.stage == Stage.STOPPING) {
            return;
        }
        // A minimized/unavailable surface can skip the AFTER-present hook. Keep
        // the finish bound on renderFrame's HEAD as well, without extending MEASURE.
        if (this.stage == Stage.RUNNING && this.segmentPhase == SegmentPhase.WAIT_REPORTS
                && System.nanoTime() - this.reportWaitStartedNanos >= BenchmarkReportWait.TIMEOUT_NANOS) {
            fail(minecraft, "closed measurement reports did not drain before timeout");
            return;
        }
        if (!minecraft.isGameLoadFinished() || minecraft.level == null || minecraft.player == null) {
            return;
        }
        if (!this.originalClientStateCaptured) {
            for (SoundSource source : SoundSource.values()) {
                if (minecraft.options.getFinalSoundSourceVolume(source) != 0.0f) {
                    fail(minecraft, "benchmark audio is audible for " + source);
                    return;
                }
            }
            Metallum.LOGGER.info("METALLUM_BENCHMARK_AUDIO master=0.0 all_categories_muted=true");
            Window window = minecraft.getWindow();
            this.originalFullscreenMode = window.getPreferredFullscreenVideoMode();
            this.originalCameraType = minecraft.options.getCameraType();
            this.originalCameraEntity = minecraft.getCameraEntity();
            this.originalClientStateCaptured = true;
        }
        // Automated runs intentionally have no input. Keep Minecraft's AFK
        // limiter from replacing the requested uncapped framerate with 30 FPS.
        minecraft.getFramerateLimitTracker().onInputReceived();
        maintainSurvivalGuard(minecraft);
        if (this.route != null && minecraft.level != null && minecraft.level.tickRateManager().isFrozen()) {
            lockPlayerPose(minecraft);
        }
        if (this.survivalGuardFailure != null) {
            fail(minecraft, this.survivalGuardFailure);
            return;
        }
        if (this.routeServerFailure != null) {
            fail(minecraft, this.routeServerFailure);
            return;
        }
        if (this.stage == Stage.RUNNING && this.segmentPhase == SegmentPhase.MEASURE) {
            applyVisualProbePoseForRender(minecraft, this.measuredFrames + 1);
            if (this.nightStability != null && this.route.l6DynamicShadow() == null) {
                this.nightStability.applyCamera(minecraft, this.measuredFrames + 1);
            }
        }
        if (this.stage == Stage.RUNNING) {
            return;
        }
        if (this.configurationError != null) {
            fail(minecraft, this.configurationError);
            return;
        }

        this.stageFrames++;
        Window window = minecraft.getWindow();
        switch (this.stage) {
            case PREPARE_DISPLAY -> {
                String failure = this.display.advance(window, this.survivalGuardApplied);
                if (failure != null) {
                    fail(minecraft, failure);
                } else if (this.display.ready()) {
                    transition(Stage.WAIT_ROUTE);
                }
            }
            case WAIT_ROUTE -> waitForRoute(minecraft);
            default -> {
            }
        }
    }

    public void onPresentedFrame(final Minecraft minecraft,
            final SourcePresentationDisposition disposition,
            final FrameInterpolationCommitBoundary.Status preparationStatus) {
        if (this.stage != Stage.RUNNING) {
            return;
        }
        MetalDevice l6Device = MetalDevice.getInstance();
        if (l6Device != null && (disposition != SourcePresentationDisposition.SOURCE_SUBMITTED
                || this.segmentPhase != SegmentPhase.MEASURE)) {
            l6Device.consumeL6PreparedFrameForPresentedSource(0);
        }
        if (this.segmentPhase == SegmentPhase.WARMUP || this.segmentPhase == SegmentPhase.MEASURE) {
            if (this.segmentPhase == SegmentPhase.MEASURE) {
                this.measurementSourceDispositions[disposition.ordinal()]++;
                this.measurementSourcePreparationStatuses[preparationStatus.ordinal()]++;
            }
            if (disposition == SourcePresentationDisposition.NOT_ATTEMPTED) {
                fail(minecraft, "surface presentation hook has no source disposition");
                return;
            }
            if (disposition != SourcePresentationDisposition.SOURCE_SUBMITTED) {
                if (++this.consecutiveRejectedSourceFrames > this.route.timeoutFrames()) {
                    fail(minecraft, "source presentation admission did not recover before timeout");
                }
                return;
            }
            this.consecutiveRejectedSourceFrames = 0;
        }
        String lightingAdmissionFailure = verifyLightingAdmission(minecraft);
        if (lightingAdmissionFailure != null) {
            if (l6Device != null) {
                l6Device.consumeL6PreparedFrameForPresentedSource(0);
            }
            fail(minecraft, lightingAdmissionFailure);
            return;
        }
        if (this.advancedTelemetryRequalificationPending) {
            if (l6Device != null) {
                l6Device.consumeL6PreparedFrameForPresentedSource(0);
            }
            if (this.segmentPhase != SegmentPhase.WARMUP && this.sourceCapSequence.isEmpty()) {
                fail(minecraft, "Advanced telemetry was lost outside warmup; measurement is invalid");
                return;
            }
            this.advancedTelemetryRequalificationSourceFrames++;
            if (this.advancedTelemetryRequalificationSourceFrames >= 120
                    || System.nanoTime() - this.advancedTelemetryRequalificationStartedNanos
                    >= 2_000_000_000L) {
                fail(minecraft, "Advanced telemetry did not requalify within the bounded warmup window");
            }
            return;
        }
        if (this.advancedTelemetryRequalificationCompleted) {
            this.advancedTelemetryRequalificationCompleted = false;
            if (this.segmentPhase == SegmentPhase.WARMUP) {
                this.segmentFrame = 0;
                Metallum.LOGGER.info(
                        "METALLUM_BENCHMARK EVENT=ADVANCED_REQUALIFICATION_WARMUP_RESTART "
                                + "segment={} generation={} status=PASS",
                        this.segmentIndex,
                        AdvancedLightingRuntime.benchmarkStatus().frame().generationId()
                );
            } else if (!this.sourceCapSequence.isEmpty()) {
                Metallum.LOGGER.info(
                        "METALLUM_BENCHMARK EVENT=ADVANCED_REQUALIFICATION_CAP_PHASE_CONTINUE "
                                + "phase={} measured_frame={} cap_fps={}",
                        this.sourceCapSequenceIndex + 1,
                        this.measuredFrames,
                        this.sourceCapSequence.get(this.sourceCapSequenceIndex)
                );
            }
        }
        if (l6Device != null && disposition == SourcePresentationDisposition.SOURCE_SUBMITTED
                && this.segmentPhase == SegmentPhase.MEASURE) {
            l6Device.consumeL6PreparedFrameForPresentedSource(this.measuredFrames + 1);
        }
        String runtimeMismatch = runtimePacingMismatch(minecraft);
        if (runtimeMismatch != null) {
            fail(minecraft, runtimeMismatch);
            return;
        }
        if (!this.display.isTargetFramebuffer(minecraft.getWindow())) {
            fail(minecraft, "benchmark framebuffer changed during measurement");
            return;
        }
        if (GiTransportRuntime.isPopulationRequested() && GiTransportRuntime.isInvalid()) {
            fail(minecraft, "G4 transport became invalid: " + GiTransportRuntime.invalidReason());
            return;
        }
        if (GiLiveRuntime.isRequested()
                && GiLiveRuntime.admissionState() == GiLiveRuntime.AdmissionState.INVALID) {
            fail(minecraft, "G6 live GI became invalid: " + GiLiveRuntime.invalidReason());
            return;
        }
        // A live field can be fully built while an invalid carrier prevents
        // every terrain draw from sampling it. Report that failure directly.
        if (GiReceiverRuntime.isRequested()
                && (GiReceiverRuntime.admission().state()
                == GiReceiverRuntime.AdmissionState.INVALID
                || GiReceiverRuntime.admission().carrierSkipCount() != 0L)) {
            fail(minecraft, "G5 receiver became invalid: "
                    + (GiReceiverRuntime.admission().carrierSkipCount() != 0L
                    ? GiReceiverRuntime.admission().lastCarrierSkipReason()
                    : GiReceiverRuntime.admission().invalidReason()));
            return;
        }
        if (GiTransportRuntime.isPopulationRequested()
                && this.segmentPhase != SegmentPhase.WARMUP
                && !GiTransportRuntime.isResolvedReady()) {
            fail(minecraft, "G4 transport is not READY outside benchmark warmup");
            return;
        }
        if (!driveVisualImageProbeLifecycle(minecraft)) return;

        switch (this.segmentPhase) {
            case WARMUP -> {
                driveL6DynamicShadow(minecraft);
                driveNetherLavaStress(minecraft);
                this.segmentFrame++;
                if (GiTransportRuntime.isPopulationRequested()
                        && this.segmentFrame >= G4_ADMISSION_TIMEOUT_FRAMES
                        && !GiTransportRuntime.isResolvedReady()) {
                    fail(minecraft, "G4 transport did not resolve READY within 240 warmup frames");
                    return;
                }
                if (this.segmentFrame >= this.warmupFrames) {
                    if (GiTransportRuntime.isPopulationRequested()
                            && !GiTransportRuntime.isResolvedReady()) {
                        fail(minecraft, "G4 transport did not resolve READY before measurement");
                        return;
                    }
                    beginBoundaryCheck(minecraft, RouteCheckEvent.MEASURE_START);
                }
            }
            case WAIT_MEASURE_START_CHECK, WAIT_MEASURE_END_CHECK -> pollBoundaryCheck(minecraft);
            case WAIT_REPORTS -> pollBenchmarkReports(minecraft);
            case MEASURE -> {
                this.segmentFrame++;
                this.measuredFrames++;
                TerrainBatchVolume.endFrame();
                if (this.measurementTimingBoundary.closeAfterPresentedSource(
                        this.measuredFrames, this.measureFrames)
                        && MetalGpuTiming.isReportEnabled()) {
                    // This hook runs after the final surface present. Close now, before
                    // screenshot/readback work can register a next-frame command buffer.
                    MetalGpuTiming.completeBenchmark(
                            this.segmentIndex, this.sequence.get(this.segmentIndex).name()
                    );
                    Metallum.LOGGER.info(
                            "METALLUM_BENCHMARK EVENT=GPU_TIMING_MEASURE_CLOSE index={} "
                                    + "measured_frame={} reason=final_source_present",
                            this.segmentIndex + 1, this.measuredFrames
                    );
                }
                if (!advanceSpatialSourceCapSequence(minecraft)) {
                    return;
                }
                if (this.nightStability != null) {
                    this.nightStability.step(minecraft, this.measuredFrames, this.measureFrames);
                    if (this.nightStability.failure() != null) {
                        fail(minecraft, this.nightStability.failure());
                        return;
                    }
                }
                driveL6DynamicShadow(minecraft);
                auditVisualProbeMotion(minecraft);
                driveTorchEpoch(minecraft);
                driveVisualProbeReadiness(minecraft);
                driveVisualProbeGpuDirectProbe(minecraft);
                driveVisualProbeGpuFieldProbe(minecraft);
                driveG6Matrix(minecraft);
                driveNetherLavaStress(minecraft);
                if (this.stage != Stage.RUNNING) {
                    return;
                }
                if (this.captureScreenshots
                        && this.route.torchEpoch() != null
                        && this.route.visualProbe() == null
                        && this.measuredFrames == G6_TORCH_ON_SCREENSHOT_MEASURED_FRAME) {
                    if (!this.torchEpochAppliedLogged || this.torchEpochRemovalRequested) {
                        fail(minecraft, "Torch-on reference frame is outside the confirmed torch epoch");
                        return;
                    }
                    TorchEpochConfig torch = this.route.torchEpoch();
                    if (torch == null || minecraft.level == null
                            || !minecraft.level.getBlockState(torch.position()).is(Blocks.TORCH)) {
                        fail(minecraft, "Torch-on reference lacks the synchronized client torch state");
                        return;
                    }
                    if (!minecraft.levelRenderer.hasRenderedAllSections()) {
                        fail(minecraft, "Torch-on reference terrain rebuild is still pending");
                        return;
                    }
                    Screenshot.grab(minecraft, false);
                    Metallum.LOGGER.info(
                            "METALLUM_BENCHMARK EVENT=SCREENSHOT_REQUESTED index={} mode={} phase=TORCH_ON measured_frame={}",
                            this.segmentIndex + 1,
                            this.sequence.get(this.segmentIndex),
                            this.measuredFrames
                    );
                }
                VisualProbeConfig visualProbe = this.route.visualProbe();
                boolean visualCaptureRequested = this.captureScreenshots || GiVisualImageProbe.enabled();
                if (visualCaptureRequested
                        && visualProbe != null
                        && visualProbe.capturesFrame(this.measuredFrames)
                        && this.visualProbeReadyMeasuredFrame < 0) {
                    fail(minecraft, "GI visual probe reached a scheduled capture before its current G6 readiness barrier");
                    return;
                }
                if (visualCaptureRequested
                        && visualProbe != null
                        && visualProbe.capturesFrame(this.measuredFrames)
                        && !visualProbePreparedPoseMatches(minecraft, this.measuredFrames)) {
                    fail(minecraft, "GI visual probe capture does not match the pose prepared for this presented frame");
                    return;
                }
                if (visualCaptureRequested
                        && visualProbe != null
                        && GiLiveRuntime.isRequested()
                        && visualProbe.capturesFrame(this.measuredFrames)
                        && (!this.visualProbeGpuDirectProbeCompleted
                        || !this.visualProbeGpuFieldProbeCompleted)) {
                    fail(minecraft, "GI visual probe reached a scheduled capture before its G3/G6 GPU field probes completed");
                    return;
                }
                if (visualCaptureRequested
                        && visualProbe != null
                        && this.visualProbeReadyMeasuredFrame >= 0
                        && visualProbe.capturesFrame(this.measuredFrames)) {
                    GiLiveRuntime.FinalSnapshot captureReceipt = null;
                    String receiptKind = "GI_DISABLED";
                    if (GiLiveRuntime.isRequested()) {
                        captureReceipt = GiLiveRuntime.finalSnapshot();
                        boolean currentReceipt = visualProbeCurrentExpectedReceipt(
                                captureReceipt,
                                GiLiveRuntime.deviceGeneration(),
                                this.visualProbePreTorchFieldGeneration,
                                this.visualProbePreTorchSourceTick,
                                visualProbe
                        );
                        if (!currentReceipt && (visualProbe.sourceEnabled()
                                ? !visualProbePostTorchContinuityReceipt(
                                captureReceipt,
                                GiLiveRuntime.deviceGeneration(),
                                this.visualProbePreTorchFieldGeneration,
                                this.visualProbePreTorchSourceTick
                        ) : true)) {
                            fail(minecraft, "GI visual probe capture lacks a current or retained post-torch all-cascade binding");
                            return;
                        }
                        if (!visualProbeBindingCountersPass(
                                this.visualProbeMotionBaselineZeroBindings,
                                this.visualProbeMotionBaselineFieldBindings,
                                captureReceipt.terrainZeroBindings(),
                                captureReceipt.terrainFieldBindings(),
                                captureReceipt.terrainBindings(),
                                GiLiveRuntime.latestTerrainAllCascadeBindingIsUsable(
                                        captureReceipt, GiLiveRuntime.deviceGeneration()
                                )
                        )) {
                            fail(minecraft, "GI visual probe stationary/motion capture lacks a no-zero field-binding advance: "
                                    + giG6CensusSummary(captureReceipt, GiLiveRuntime.deviceGeneration()));
                            return;
                        }
                        receiptKind = currentReceipt ? "G6_CURRENT" : "G6_RETAINED";
                    }
                    if (!this.torchEpochAppliedLogged || this.torchEpochRemovalRequested) {
                        fail(minecraft, "GI visual probe capture is outside the confirmed torch epoch");
                        return;
                    }
                    if (minecraft.level == null
                            || !visualProbeRigMatches(minecraft.level, visualProbe)
                            || !visualProbeConfirmedSourceState(minecraft.level, visualProbe)) {
                        fail(minecraft, "GI visual probe lacks its synchronized rig or torch state");
                        return;
                    }
                    if (!minecraft.levelRenderer.hasRenderedAllSections()) {
                        fail(minecraft, "GI visual probe terrain rebuild is still pending");
                        return;
                    }
                    if (this.captureScreenshots) Screenshot.grab(minecraft, false);
                    String imageCaptureFailure = captureVisualImageProbe(
                            minecraft, visualProbe, visualProbe.captureIndex(this.measuredFrames)
                    );
                    if (imageCaptureFailure != null) {
                        fail(minecraft, imageCaptureFailure);
                        return;
                    }
                    Metallum.LOGGER.info(
                            "METALLUM_BENCHMARK EVENT=GI_VISUAL_PROBE_SCREENSHOT index={} "
                                    + "phase=TORCH_ON pose_phase={} measured_frame={} pose_frame={} pose_match=true ready_frame={} "
                                    + "capture_after_ready_frames={} rig={} "
                                    + "direct_path=OCCLUDED bounce_path=OPEN receipt={} "
                                    + "field_generation={} source_tick={} ready_mask={} "
                                    + "zero_before={} zero_now={} field_before={} field_now={} "
                                    + "camera_pose={},{},{};{},{} camera_eye={},{},{} "
                                    + "reflector={} source={}",
                            visualProbe.captureIndex(this.measuredFrames),
                            this.measuredFrames < visualProbe.orbitStartFrame()
                                    ? "STATIONARY_XPLUS" : "MOTION_XPLUS",
                            this.measuredFrames,
                            this.visualProbePreparedPoseFrame,
                            this.visualProbeReadyMeasuredFrame,
                            this.measuredFrames - this.visualProbeReadyMeasuredFrame,
                            visualProbe.rigId(), receiptKind,
                            captureReceipt == null ? 0L : captureReceipt.fieldGeneration(),
                            captureReceipt == null ? -1L : captureReceipt.sourceTick(),
                            captureReceipt == null ? 0 : captureReceipt.readyMask(),
                            captureReceipt == null ? 0L : this.visualProbeMotionBaselineZeroBindings,
                            captureReceipt == null ? 0L : captureReceipt.terrainZeroBindings(),
                            captureReceipt == null ? 0L : this.visualProbeMotionBaselineFieldBindings,
                            captureReceipt == null ? 0L : captureReceipt.terrainFieldBindings(),
                            minecraft.player.getX(), minecraft.player.getY(), minecraft.player.getZ(),
                            minecraft.player.getYRot(), minecraft.player.getXRot(),
                            minecraft.player.getX(), minecraft.player.getEyeY(), minecraft.player.getZ(),
                            visualProbe.reflector(), visualProbe.sourceEnabled() ? "on" : "off"
                    );
                }
                String visualVideoFailure = driveVisualProbeVideoCapture(minecraft, visualProbe);
                if (visualVideoFailure != null) {
                    fail(minecraft, visualVideoFailure);
                    return;
                }
                if (this.captureScreenshots
                        && this.fiValidationRequired
                        && this.segmentIndex == this.sequence.size() - 1
                        && this.measuredFrames == Math.max(1, this.measureFrames - 60)) {
                    Screenshot.grab(minecraft, false);
                    Metallum.LOGGER.info(
                            "METALLUM_BENCHMARK EVENT=SCREENSHOT_REQUESTED index={} mode={} phase=MEASURE_TAIL",
                            this.segmentIndex + 1,
                            this.sequence.get(this.segmentIndex)
                    );
                }
                if (this.measuredFrames >= this.measureFrames) {
                    logSourcePresentationCensus();
                    if (this.route.visualProbe() != null
                            && GiLiveRuntime.isRequested()
                            && (!this.visualProbeMotionCompleted
                            || !this.visualProbeGpuDirectProbeCompleted
                            || !this.visualProbeGpuFieldProbeCompleted)) {
                        fail(minecraft, "GI visual probe did not complete its motion audit or G3/G6 GPU field probes");
                        return;
                    }
                    String g6MatrixFailure = completeG6Matrix();
                    if (g6MatrixFailure != null) {
                        fail(minecraft, g6MatrixFailure);
                        return;
                    }
                    String l6CoverageFailure = completeL6DynamicShadowCoverage();
                    if (l6CoverageFailure != null) {
                        fail(minecraft, l6CoverageFailure);
                        return;
                    }
                    if (this.fiValidationRequired && this.segmentIndex == this.sequence.size() - 1) {
                        String failure = this.fiMeasurement.finish();
                        if (failure != null) {
                            fail(minecraft, failure);
                            return;
                        }
                    }
                    if (this.route != null && ("nether-lava-stress-v1".equals(this.route.routeId())
                            || isPregeneratedNether())) {
                        Metallum.LOGGER.info(
                                "METALLUM_BENCHMARK EVENT=NETHER_LAVA_TELEMETRY route={} {}",
                                this.route.routeId(),
                                com.metallum.client.lighting.AdvancedLightRegistry.getTelemetryString()
                        );
                    }
                    TerrainBatchVolume.finish();
                    logSegmentEvent("MEASURE_END");
                    beginBoundaryCheck(minecraft, RouteCheckEvent.MEASURE_END);
                }
            }
        }
    }

    private void logSourcePresentationCensus() {
        StringJoiner dispositions = new StringJoiner(",");
        for (SourcePresentationDisposition value : SourcePresentationDisposition.values()) {
            dispositions.add(value.name().toLowerCase(Locale.ROOT) + "="
                    + this.measurementSourceDispositions[value.ordinal()]);
        }
        StringJoiner preparationStatuses = new StringJoiner(",");
        for (FrameInterpolationCommitBoundary.Status value : FrameInterpolationCommitBoundary.Status.values()) {
            preparationStatuses.add(value.name().toLowerCase(Locale.ROOT) + "="
                    + this.measurementSourcePreparationStatuses[value.ordinal()]);
        }
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=SOURCE_PRESENT_CENSUS source_frames={} dispositions={} preparation_statuses={}",
                java.util.Arrays.stream(this.measurementSourceDispositions).sum(),
                dispositions,
                preparationStatuses
        );
    }

    private boolean advanceSpatialSourceCapSequence(final Minecraft minecraft) {
        if (this.sourceCapSequence.isEmpty()
                || this.measuredFrames - this.sourceCapPhaseStartFrame < this.sourceCapPhaseFrames) {
            return true;
        }
        if (this.measuredFrames - this.sourceCapPhaseStartFrame != this.sourceCapPhaseFrames) {
            fail(minecraft, "source-cap phase missed its exact 300-source-frame boundary");
            return false;
        }
        if (!finishSpatialSourceCapPhase(minecraft)) {
            return false;
        }
        if (this.sourceCapSequenceIndex + 1 >= this.sourceCapSequence.size()) {
            return true;
        }
        this.sourceCapSequenceIndex++;
        int nextCap = this.sourceCapSequence.get(this.sourceCapSequenceIndex);
        minecraft.options.framerateLimit().set(nextCap);
        minecraft.getFramerateLimitTracker().setFramerateLimit(nextCap);
        this.expectedMaxFps = nextCap;
        return beginSpatialSourceCapPhase(minecraft);
    }

    private boolean beginSpatialSourceCapPhase(final Minecraft minecraft) {
        this.sourceCapPhaseStartFrame = this.measuredFrames;
        this.sourceCapPhaseStartMonotonicNanos = System.nanoTime();
        if ("1".equals(System.getenv("METALLUM_L2_TIMING_DETAIL"))) {
            MetalNativeBridge.metallum_frame_interpolation_timed_interval_percentiles_reset_v1();
        }
        System.arraycopy(this.measurementSourceDispositions, 0,
                this.sourceCapPhaseDispositionStart, 0, this.measurementSourceDispositions.length);
        System.arraycopy(this.measurementSourcePreparationStatuses, 0,
                this.sourceCapPhasePreparationStart, 0, this.measurementSourcePreparationStatuses.length);
        try {
            for (int index = 0; index < FI_SOURCE_CAP_PHASE_COUNTERS.length; index++) {
                this.sourceCapPhaseCounterStart[index] =
                        MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                                FI_SOURCE_CAP_PHASE_COUNTERS[index]);
            }
        } catch (RuntimeException | LinkageError unavailable) {
            fail(minecraft, "source-cap phase telemetry counters are unavailable");
            return false;
        }
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=SOURCE_CAP_PHASE_START phase={} cap_fps={} source_frame_start={} phase_frames={} wallclock_unix_ms={} monotonic_nanos={}",
                this.sourceCapSequenceIndex + 1,
                this.sourceCapSequence.get(this.sourceCapSequenceIndex),
                this.sourceCapPhaseStartFrame,
                this.sourceCapPhaseFrames,
                System.currentTimeMillis(),
                this.sourceCapPhaseStartMonotonicNanos
        );
        return true;
    }

    private boolean finishSpatialSourceCapPhase(final Minecraft minecraft) {
        long endedAt = System.nanoTime();
        long intervalP50Nanos = 0;
        long intervalP95Nanos = 0;
        long intervalMaxNanos = 0;
        long sourcePresentP50Nanos = 0;
        long sourcePresentP95Nanos = 0;
        long sourcePresentMaxNanos = 0;
        if ("1".equals(System.getenv("METALLUM_L2_TIMING_DETAIL"))) {
            intervalP50Nanos = MetalNativeBridge
                    .metallum_frame_interpolation_timed_interval_percentile_v1(50);
            intervalP95Nanos = MetalNativeBridge
                    .metallum_frame_interpolation_timed_interval_percentile_v1(95);
            intervalMaxNanos = MetalNativeBridge
                    .metallum_frame_interpolation_timed_interval_percentile_v1(100);
            sourcePresentP50Nanos = MetalNativeBridge
                    .metallum_frame_interpolation_source_present_latency_percentile_v1(50);
            sourcePresentP95Nanos = MetalNativeBridge
                    .metallum_frame_interpolation_source_present_latency_percentile_v1(95);
            sourcePresentMaxNanos = MetalNativeBridge
                    .metallum_frame_interpolation_source_present_latency_percentile_v1(100);
        }
        long[] counterDeltas = new long[FI_SOURCE_CAP_PHASE_COUNTERS.length];
        try {
            for (int index = 0; index < FI_SOURCE_CAP_PHASE_COUNTERS.length; index++) {
                long current = MetalNativeBridge.metallum_frame_interpolation_telemetry_counter_v1(
                        FI_SOURCE_CAP_PHASE_COUNTERS[index]);
                counterDeltas[index] = frameInterpolationTransportCounterDelta(
                        this.sourceCapPhaseCounterStart[index], current);
            }
        } catch (RuntimeException | LinkageError unavailable) {
            fail(minecraft, "source-cap phase telemetry counters became unavailable");
            return false;
        }
        StringJoiner dispositions = new StringJoiner(",");
        for (SourcePresentationDisposition value : SourcePresentationDisposition.values()) {
            long count = this.measurementSourceDispositions[value.ordinal()]
                    - this.sourceCapPhaseDispositionStart[value.ordinal()];
            dispositions.add(value.name().toLowerCase(Locale.ROOT) + "=" + count);
        }
        StringJoiner preparationStatuses = new StringJoiner(",");
        for (FrameInterpolationCommitBoundary.Status value : FrameInterpolationCommitBoundary.Status.values()) {
            long count = this.measurementSourcePreparationStatuses[value.ordinal()]
                    - this.sourceCapPhasePreparationStart[value.ordinal()];
            preparationStatuses.add(value.name().toLowerCase(Locale.ROOT) + "=" + count);
        }
        StringJoiner nativeDeltas = new StringJoiner(",");
        for (int index = 0; index < FI_SOURCE_CAP_PHASE_COUNTERS.length; index++) {
            nativeDeltas.add(FI_SOURCE_CAP_PHASE_COUNTER_NAMES[index] + "=" + counterDeltas[index]);
        }
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=SOURCE_CAP_PHASE_END phase={} cap_fps={} source_frame_start={} source_frame_end={} phase_frames={} wallclock_unix_ms={} monotonic_start_nanos={} monotonic_end_nanos={} elapsed_ms={} on_glass_p50_ms={} on_glass_p95_ms={} on_glass_max_ms={} source_present_latency_metric={} source_present_p50_ms={} source_present_p95_ms={} source_present_max_ms={} dispositions={} preparation_statuses={} native_deltas={}",
                this.sourceCapSequenceIndex + 1,
                this.sourceCapSequence.get(this.sourceCapSequenceIndex),
                this.sourceCapPhaseStartFrame,
                this.measuredFrames,
                this.measuredFrames - this.sourceCapPhaseStartFrame,
                System.currentTimeMillis(),
                this.sourceCapPhaseStartMonotonicNanos,
                endedAt,
                (endedAt - this.sourceCapPhaseStartMonotonicNanos) / 1_000_000.0,
                intervalP50Nanos / 1_000_000.0,
                intervalP95Nanos / 1_000_000.0,
                intervalMaxNanos / 1_000_000.0,
                this.fiValidationRequired
                        ? "FI_SOURCE_READY_TO_REAL_PRESENT"
                        : "NOT_APPLICABLE_FI_DISABLED",
                sourcePresentP50Nanos / 1_000_000.0,
                sourcePresentP95Nanos / 1_000_000.0,
                sourcePresentMaxNanos / 1_000_000.0,
                dispositions,
                preparationStatuses,
                nativeDeltas
        );
        return true;
    }

    private void driveTorchEpoch(final Minecraft minecraft) {
        TorchEpochConfig config = this.route.torchEpoch();
        if (config == null || this.torchEpochFinished) {
            return;
        }
        if (this.torchEpochFailure != null) {
            fail(minecraft, this.torchEpochFailure);
            return;
        }
        if (!this.torchEpochRequested
                && this.measuredFrames == config.applyAfterMeasuredFrames()) {
            beginTorchEpoch(minecraft, config);
        }
        if (this.torchEpochRequested && !this.torchEpochAppliedLogged) {
            pollTorchEpoch(minecraft, config);
        }
        if (this.stage != Stage.RUNNING) {
            return;
        }
        if (config.removesTorch()
                && !this.torchEpochRemovalRequested
                && this.measuredFrames == config.removeAfterMeasuredFrames()) {
            beginTorchEpochRemoval(minecraft, config);
        }
        if (this.torchEpochRemovalRequested && !this.torchEpochRemovedLogged) {
            pollTorchEpochRemoval(minecraft, config);
        }
        if (this.stage != Stage.RUNNING) {
            return;
        }
        if (this.measuredFrames == config.endMeasuredFrame()) {
            finishTorchEpoch(minecraft, config);
        }
    }

    /** Applies the pose before the frame is rendered; the post-present hook only audits it. */
    private void applyVisualProbePoseForRender(
            final Minecraft minecraft,
            final int presentedFrame
    ) {
        VisualProbeConfig config = this.route.visualProbe();
        if (config == null || minecraft.player == null) {
            return;
        }
        double x = this.route.x();
        double y = this.route.y();
        double z = this.route.z();
        float yaw = this.route.yaw();
        float pitch = this.route.pitch();
        if (presentedFrame >= config.orbitStartFrame()
                && presentedFrame < config.orbitEndFrame()) {
            double phase = (presentedFrame - config.orbitStartFrame())
                    * (Math.PI * 2.0D / config.orbitPeriodFrames());
            x += config.orbitTranslationRadiusBlocks()
                    * (Math.cos(phase) - 1.0D);
            z += config.orbitTranslationRadiusBlocks()
                    * Math.sin(phase);
            yaw += (float) (Math.sin(phase) * config.orbitYawAmplitudeDegrees());
            pitch = Mth.clamp(
                    pitch + (float) (Math.sin(phase * 0.5D)
                            * config.orbitPitchAmplitudeDegrees()),
                    -90.0F, 90.0F
            );
        }
        minecraft.player.setPos(x, y, z);
        // Camera.update uses Entity.getPosition(partialTick), which interpolates xo/yo/zo
        // rather than only the renderer's xOld/yOld/zOld fields. Pin both pairs so the
        // actual GameRenderer camera follows the declared pose on this rendered frame.
        minecraft.player.xo = x;
        minecraft.player.yo = y;
        minecraft.player.zo = z;
        minecraft.player.xOld = x;
        minecraft.player.yOld = y;
        minecraft.player.zOld = z;
        minecraft.player.setDeltaMovement(0.0D, 0.0D, 0.0D);
        minecraft.player.setYRot(yaw);
        minecraft.player.setXRot(pitch);
        minecraft.player.yRotO = yaw;
        minecraft.player.xRotO = pitch;
        this.visualProbePreparedPoseFrame = presentedFrame;
        this.visualProbePreparedPoseX = x;
        this.visualProbePreparedPoseY = y;
        this.visualProbePreparedPoseZ = z;
        this.visualProbePreparedPoseYaw = yaw;
        this.visualProbePreparedPosePitch = pitch;
    }

    private boolean visualProbePreparedPoseMatches(
            final Minecraft minecraft,
            final int presentedFrame
    ) {
        if (minecraft.player == null || this.visualProbePreparedPoseFrame != presentedFrame) {
            return false;
        }
        return Math.abs(minecraft.player.getX() - this.visualProbePreparedPoseX) <= 0.0001D
                && Math.abs(minecraft.player.getY() - this.visualProbePreparedPoseY) <= 0.0001D
                && Math.abs(minecraft.player.getZ() - this.visualProbePreparedPoseZ) <= 0.0001D
                && Math.abs(Mth.wrapDegrees(
                        minecraft.player.getYRot() - this.visualProbePreparedPoseYaw
                )) <= 0.001F
                && Math.abs(minecraft.player.getXRot() - this.visualProbePreparedPosePitch)
                        <= 0.001F;
    }

    private boolean driveVisualImageProbeLifecycle(final Minecraft minecraft) {
        if (visualImageProbeLifecycleComplete(
                GiVisualImageProbe.enabled(), this.visualImageProbeArtifactsValidated
        )) return true;
        if (!this.visualProbeVideoResolved) {
            String videoFlag = System.getenv("METALLUM_GI_VISUAL_VIDEO");
            if (videoFlag == null || videoFlag.equals("0")) {
                this.visualProbeVideoEnabled = false;
            } else if (videoFlag.equals("1")) {
                this.visualProbeVideoEnabled = true;
            } else {
                fail(minecraft, "METALLUM_GI_VISUAL_VIDEO must be 0 or 1");
                return false;
            }
            this.visualProbeVideoResolved = true;
        }
        if (this.route == null || this.route.visualProbe() == null) {
            fail(minecraft, "GI raw image probe is only valid on the isolated GI visual fixture");
            return false;
        }
        if (this.visualImageProbe != null && this.visualImageProbe.failure() != null) {
            fail(minecraft, "GI raw image probe failed: " + this.visualImageProbe.failure());
            return false;
        }
        if (this.visualImageProbe == null) {
            if (this.segmentPhase != SegmentPhase.WARMUP) {
                fail(minecraft, "GI raw image probe was not allocated during warm-up");
                return false;
            }
            String directory = System.getenv("METALLUM_GI_VISUAL_IMAGE_DIR");
            if (directory == null || directory.isBlank()) {
                fail(minecraft, "METALLUM_GI_VISUAL_IMAGE_DIR is required when GI image probing is enabled");
                return false;
            }
            try {
                this.visualImageProbeDirectory = Path.of(directory).toAbsolutePath();
                this.visualImageProbe = GiVisualImageProbe.create(
                        RenderSystem.getDevice(), this.visualImageProbeDirectory
                );
                if (this.visualImageProbe == null) {
                    fail(minecraft, "GI raw image probe was enabled but its staging buffer was not created");
                    return false;
                }
                Metallum.LOGGER.info(
                        "METALLUM_BENCHMARK EVENT=GI_VISUAL_PROBE_GPU_IMAGE_READY route={} directory={} capacity={} status=PASS",
                        this.route.routeId(), this.visualImageProbeDirectory,
                        GiVisualImageProbe.STAGING_BYTES
                );
            } catch (RuntimeException exception) {
                fail(minecraft, "could not allocate GI raw image probe: " + exception);
                return false;
            }
        }
        return true;
    }

    static boolean visualImageProbeLifecycleComplete(
            final boolean enabled, final boolean artifactsValidated
    ) {
        return !enabled || artifactsValidated;
    }

    static boolean visualProbeVideoFrameIsScheduled(
            final int measuredFrame, final int startFrame, final int endFrameExclusive,
            final int stepFrames
    ) {
        return stepFrames > 0 && measuredFrame >= startFrame && measuredFrame < endFrameExclusive
                && Math.floorMod(measuredFrame - startFrame, stepFrames) == 0;
    }

    private String captureVisualImageProbe(
            final Minecraft minecraft, final VisualProbeConfig config, final int captureIndex
    ) {
        if (captureIndex != this.visualImageProbeCaptureCount + 1
                || captureIndex < 1 || captureIndex > this.visualImageProbeLabels.length) {
            return "GI raw image capture index is not the next exact fixture capture";
        }
        String label = "gi-" + (GiLiveRuntime.isRequested() ? "on" : "off")
                + "-" + config.reflector() + "-" + (config.sourceEnabled() ? "on" : "off")
                + "-" + String.format(Locale.ROOT, "%02d", captureIndex)
                + "-" + this.sequence.get(this.segmentIndex).name().toLowerCase(Locale.ROOT);
        String failure = submitVisualImageProbe(minecraft, config, label, captureIndex, "fixed");
        if (failure != null) return failure;
        this.visualImageProbeLabels[captureIndex - 1] = label;
        this.visualImageProbeCaptureCount++;
        return null;
    }

    /**
     * Optional, bounded motion preview. It reuses the single 128x128 staging allocation used
     * by the four fixed captures, skipping a scheduled frame whenever the prior copy is pending.
     */
    private String driveVisualProbeVideoCapture(
            final Minecraft minecraft, final VisualProbeConfig config
    ) {
        if (!this.visualProbeVideoEnabled || config == null || !GiVisualImageProbe.enabled()
                || !visualProbeVideoFrameIsScheduled(
                this.measuredFrames, VISUAL_PROBE_VIDEO_START_FRAME,
                VISUAL_PROBE_VIDEO_END_FRAME, VISUAL_PROBE_VIDEO_STEP_FRAMES
        )) return null;
        if (this.visualProbeVideoCaptureCount + this.visualProbeVideoSkippedPending
                + this.visualProbeVideoSkippedFixedCapture >= this.visualProbeVideoFrames.length) {
            return "GI visual motion preview exceeded its fixed 40-frame schedule";
        }
        if (config.captureIndex(this.measuredFrames) > 0) {
            this.visualProbeVideoSkippedFixedCapture++;
            return null;
        }
        if (this.visualImageProbe == null || this.visualImageProbe.pending()) {
            this.visualProbeVideoSkippedPending++;
            return null;
        }
        if (this.visualImageProbe.failure() != null) {
            return "GI visual motion preview probe failed: " + this.visualImageProbe.failure();
        }
        if (!visualProbePreparedPoseMatches(minecraft, this.measuredFrames)) {
            return "GI visual motion preview camera did not match the prepared rendered pose";
        }
        if (minecraft.level == null || !visualProbeRigMatches(minecraft.level, config)
                || !visualProbeConfirmedSourceState(minecraft.level, config)
                || !minecraft.levelRenderer.hasRenderedAllSections()) {
            return "GI visual motion preview lost its synchronized fixture or terrain";
        }
        GiLiveRuntime.FinalSnapshot snapshot = null;
        if (GiLiveRuntime.isRequested()) {
            snapshot = GiLiveRuntime.finalSnapshot();
            if (!visualProbeCurrentAllCascadeReceipt(snapshot, GiLiveRuntime.deviceGeneration())
                    || !visualProbeBindingCountersPass(
                    this.visualProbeMotionBaselineZeroBindings,
                    this.visualProbeMotionBaselineFieldBindings,
                    snapshot.terrainZeroBindings(), snapshot.terrainFieldBindings(),
                    snapshot.terrainBindings(), GiLiveRuntime.latestTerrainAllCascadeBindingIsUsable(
                            snapshot, GiLiveRuntime.deviceGeneration()
                    ))) {
                return "GI visual motion preview lacks a current no-zero all-cascade field binding";
            }
        }
        int index = this.visualProbeVideoCaptureCount + 1;
        String label = "motion-" + config.reflector() + "-"
                + (config.sourceEnabled() ? "on" : "off") + "-f"
                + String.format(Locale.ROOT, "%04d", this.measuredFrames);
        String failure = submitVisualImageProbe(minecraft, config, label, index, "video");
        if (failure != null) return failure;
        this.visualProbeVideoFrames[this.visualProbeVideoCaptureCount] = this.measuredFrames;
        this.visualProbeVideoLabels[this.visualProbeVideoCaptureCount] = label;
        this.visualProbeVideoCaptureCount++;
        return null;
    }

    private String submitVisualImageProbe(
            final Minecraft minecraft, final VisualProbeConfig config,
            final String label, final int captureIndex, final String captureKind
    ) {
        if (!GiVisualImageProbe.enabled()) return null;
        if (this.visualImageProbe == null || this.visualImageProbe.failure() != null) {
            return "GI raw image probe is unavailable at its scheduled capture";
        }
        if (this.visualImageProbe.pending()) {
            return "previous GI raw image capture is still pending at the next scheduled frame";
        }
        var target = minecraft.gameRenderer.mainRenderTarget();
        var source = target.getColorTexture();
        if (source == null || source.getFormat() != GpuFormat.RGBA16_FLOAT
                || target.width < GiVisualImageProbe.MAX_EDGE
                || target.height < GiVisualImageProbe.MAX_EDGE) {
            return "GI raw image capture requires the actual RGBA16F scene target";
        }
        var camera = minecraft.gameRenderer.mainCamera();
        var cameraPosition = camera.position();
        if (!visualProbeActualCameraMatchesPlayer(minecraft, camera)) {
            return "GI raw image capture camera differs from its prepared first-person player pose";
        }
        GiLiveRuntime.FinalSnapshot snapshot = GiLiveRuntime.isRequested()
                ? GiLiveRuntime.finalSnapshot() : null;
        String component = GiLiveReceiverShaderPatcher.visualProbeComponent();
        int sourceEncoding = component == null
                ? HdrSceneState.sourceEncoding().nativeValue(true) : 2;
        long captureNanos = System.nanoTime();
        Map<String, Object> fieldIdentity = Map.ofEntries(
                Map.entry("capture_kind", captureKind),
                Map.entry("capture_index", captureIndex),
                Map.entry("capture_nanos", captureNanos),
                Map.entry("reflector", config.reflector()),
                Map.entry("source", config.sourceEnabled() ? "on" : "off"),
                Map.entry("component", component == null ? "none" : component),
                Map.entry("gi_enabled", GiLiveRuntime.isRequested()),
                Map.entry("device_generation", snapshot == null ? 0L : snapshot.deviceGeneration()),
                Map.entry("field_generation", snapshot == null ? 0L : snapshot.fieldGeneration()),
                Map.entry("source_tick", snapshot == null ? -1L : snapshot.sourceTick()),
                Map.entry("ready_mask", snapshot == null ? 0 : snapshot.readyMask()),
                Map.entry("latest_terrain_submit", snapshot == null ? -1L : snapshot.latestTerrainSubmitIndex()),
                Map.entry("latest_terrain_ready_mask", snapshot == null ? 0 : snapshot.latestTerrainReadyMask()),
                Map.entry("latest_terrain_visible_mask", snapshot == null ? 0 : snapshot.latestTerrainVisibleMask()),
                Map.entry("latest_exact_mask_nonzero", snapshot != null && snapshot.latestTerrainExactMaskNonzero()),
                Map.entry("latest_terrain_field_generation", snapshot == null ? 0L : snapshot.latestTerrainFieldGeneration()),
                Map.entry("latest_terrain_source_tick", snapshot == null ? -1L : snapshot.latestTerrainSourceTick())
        );
        GiVisualImageProbe.CaptureIdentity identity = new GiVisualImageProbe.CaptureIdentity(
                label, this.measuredFrames,
                cameraPosition.x, cameraPosition.y, cameraPosition.z,
                camera.yaw(), camera.xRot(), sourceEncoding, fieldIdentity
        );
        int x = target.width / 2 - GiVisualImageProbe.MAX_EDGE / 2;
        int y = target.height / 2 - GiVisualImageProbe.MAX_EDGE / 2;
        if (!this.visualImageProbe.capture(source, x, y,
                GiVisualImageProbe.MAX_EDGE, GiVisualImageProbe.MAX_EDGE, identity)) {
            return "GI raw image capture could not submit its asynchronous scene copy";
        }
        String event = "video".equals(captureKind)
                ? "GI_VISUAL_PROBE_VIDEO_FRAME" : "GI_VISUAL_PROBE_GPU_IMAGE";
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT={} route={} label={} index={} frame={} nanos={} component={} encoding={} crop={},{}+{}x{} camera={},{},{};{},{} status=SUBMITTED",
                event, this.route.routeId(), label, captureIndex, this.measuredFrames,
                captureNanos, component == null ? "none" : component, sourceEncoding, x, y,
                GiVisualImageProbe.MAX_EDGE, GiVisualImageProbe.MAX_EDGE,
                cameraPosition.x, cameraPosition.y, cameraPosition.z, camera.yaw(), camera.xRot()
        );
        return null;
    }

    private boolean visualProbeActualCameraMatchesPlayer(
            final Minecraft minecraft, final net.minecraft.client.Camera camera
    ) {
        if (minecraft.player == null || camera == null) return false;
        var position = camera.position();
        return Math.abs(position.x - minecraft.player.getX()) <= 0.00001D
                && Math.abs(position.y - minecraft.player.getEyeY()) <= 0.00001D
                && Math.abs(position.z - minecraft.player.getZ()) <= 0.00001D
                && Math.abs(Mth.wrapDegrees(camera.yaw() - minecraft.player.getYRot())) <= 0.0001F
                && Math.abs(camera.xRot() - minecraft.player.getXRot()) <= 0.0001F;
    }

    /**
     * Proves that ordinary client translation/rotation never published a zero terrain binding.
     * This samples the real post-present binding counters, not merely the final current receipt.
     */
    private void auditVisualProbeMotion(final Minecraft minecraft) {
        VisualProbeConfig config = this.route.visualProbe();
        if (config == null || !GiLiveRuntime.isRequested()) {
            return;
        }
        if (this.measuredFrames == config.orbitStartFrame() - 1) {
            GiLiveRuntime.FinalSnapshot baseline = GiLiveRuntime.finalSnapshot();
        if (!visualProbeCurrentAllCascadeReceipt(
                    baseline, GiLiveRuntime.deviceGeneration())) {
                fail(minecraft, "GI visual probe motion lacks a current all-cascade baseline");
                return;
            }
            if (!visualProbeBindingCountersPass(
                    this.visualProbeMotionBaselineZeroBindings,
                    this.visualProbeMotionBaselineFieldBindings,
                    baseline.terrainZeroBindings(), baseline.terrainFieldBindings(),
                    baseline.terrainBindings(), true
            )) {
                fail(minecraft, "GI visual probe motion did not preserve its readiness binding baseline");
                return;
            }
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=GI_VISUAL_PROBE_MOTION_BEGIN route={} rig={} "
                            + "next_measured_frame={} bindings={} zero_bindings={} "
                            + "field_bindings={} baseline_frame={} status=PASS",
                    this.route.routeId(), config.rigId(), config.orbitStartFrame(),
                    baseline.terrainBindings(), baseline.terrainZeroBindings(),
                    baseline.terrainFieldBindings(), this.visualProbeReadyMeasuredFrame
            );
            return;
        }
        if (this.measuredFrames < config.orbitStartFrame()
                || this.measuredFrames > config.orbitEndFrame()) {
            return;
        }
        GiLiveRuntime.FinalSnapshot snapshot = GiLiveRuntime.finalSnapshot();
        boolean countersValid = visualProbeBindingCountersPass(
                this.visualProbeMotionBaselineZeroBindings,
                this.visualProbeMotionBaselineFieldBindings,
                snapshot.terrainZeroBindings(), snapshot.terrainFieldBindings(),
                snapshot.terrainBindings(), true
        );
        if (this.visualProbeMotionBaselineBindings < 0L
                || !countersValid
                || GiLiveRuntime.admissionState() != GiLiveRuntime.AdmissionState.READY
                || !GiLiveRuntime.latestTerrainAllCascadeBindingIsUsable(
                snapshot, GiLiveRuntime.deviceGeneration())) {
            fail(minecraft, "GI visual probe motion receipt failed: baseline_bindings="
                    + this.visualProbeMotionBaselineBindings
                    + " baseline_zero=" + this.visualProbeMotionBaselineZeroBindings
                    + " baseline_field=" + this.visualProbeMotionBaselineFieldBindings
                    + " counters_valid=" + countersValid
                    + " bindings=" + snapshot.terrainBindings()
                    + " zero=" + snapshot.terrainZeroBindings()
                    + " field_bindings=" + snapshot.terrainFieldBindings()
                    + " visible_mask=" + snapshot.latestTerrainVisibleMask()
                    + "; " + giG6CensusSummary(
                    snapshot, GiLiveRuntime.deviceGeneration())
                    + "; " + giG6RuntimeSummary());
            return;
        }
        if (this.measuredFrames == config.orbitEndFrame()) {
            this.visualProbeMotionCompleted = true;
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=GI_VISUAL_PROBE_MOTION_COMPLETE route={} rig={} "
                            + "measured_frame={} bindings_before={} bindings_now={} "
                            + "zero_before={} zero_now={} field_before={} field_now={} "
                            + "zero_delta={} field_delta={} status=PASS",
                    this.route.routeId(), config.rigId(), this.measuredFrames,
                    this.visualProbeMotionBaselineBindings, snapshot.terrainBindings(),
                    this.visualProbeMotionBaselineZeroBindings, snapshot.terrainZeroBindings(),
                    this.visualProbeMotionBaselineFieldBindings, snapshot.terrainFieldBindings(),
                    snapshot.terrainZeroBindings() - this.visualProbeMotionBaselineZeroBindings,
                    snapshot.terrainFieldBindings() - this.visualProbeMotionBaselineFieldBindings
            );
        }
    }

    /**
     * Captures never sample the previous field after a server torch mutation. The barrier needs
     * a current authoritative G6 tuple, complete all-cascade readiness, an exact terrain bind,
     * and a source/field advance relative to the pre-torch baseline. Its fixed B16 stabilization
     * bound closes before the first absolute capture at measured frame 570.
     */
    private void driveVisualProbeReadiness(final Minecraft minecraft) {
        VisualProbeConfig config = this.route.visualProbe();
        if (config == null || this.visualProbeReadyMeasuredFrame >= 0) return;
        if (!this.torchEpochAppliedLogged || this.torchEpochRemovalRequested) return;
        if (!GiLiveRuntime.isRequested()) {
            // The OFF arm deliberately has no G6 field. It still uses the identical geometry,
            // torch epoch, camera motion, and absolute capture schedule as the ON arm.
            this.visualProbeReadyMeasuredFrame = this.torchEpochAppliedMeasuredFrame;
            return;
        }
        if (!config.sourceEnabled()) {
            if (visualProbeReadinessDeadlineExpired(
                    this.measuredFrames, this.torchEpochAppliedMeasuredFrame)) {
                fail(minecraft, "GI visual source-off G2 rig cells did not become known within 260 frames of AIR confirmation: "
                        + visualProbeCpuCoverageSummary(minecraft));
                return;
            }
            GiLiveRuntime.FinalSnapshot snapshot = GiLiveRuntime.finalSnapshot();
            if (!visualProbeCurrentAllCascadeReceipt(snapshot, GiLiveRuntime.deviceGeneration())) return;
            if (!visualProbeCpuSemanticCoverageKnown(minecraft)) {
                if (this.visualProbeCpuCoverageWaitStartedMeasuredFrame < 0) {
                    this.visualProbeCpuCoverageWaitStartedMeasuredFrame = this.measuredFrames;
                    Metallum.LOGGER.info(
                            "METALLUM_BENCHMARK EVENT=GI_VISUAL_PROBE_G2_WAIT route={} rig={} measured_frame={} source=off reason=exact_rig_cells_unknown status=WAIT",
                            this.route.routeId(), config.rigId(), this.measuredFrames
                    );
                }
                return;
            }
            String cpuChainFailure = verifyVisualProbeCpuChain(minecraft, config);
            if (cpuChainFailure != null) {
                fail(minecraft, cpuChainFailure);
                return;
            }
            if (!recordVisualProbeBindingBaseline(minecraft, config, snapshot)) return;
            this.visualProbeReadyMeasuredFrame = this.measuredFrames;
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=GI_VISUAL_PROBE_READY route={} rig={} measured_frame={} field_generation={} source_tick={} ready_mask={} exact_bind=true all_cascades=true reflector={} source=off status=PASS",
                    this.route.routeId(), config.rigId(), this.visualProbeReadyMeasuredFrame,
                    snapshot.fieldGeneration(), snapshot.sourceTick(), snapshot.readyMask(), config.reflector()
            );
            return;
        }
        if (this.visualProbePreTorchFieldGeneration <= 0L || this.visualProbePreTorchSourceTick < 0L) {
            fail(minecraft, "GI visual probe lacks a current pre-torch G6 receipt");
            return;
        }
        if (visualProbeReadinessDeadlineExpired(
                this.measuredFrames, this.torchEpochAppliedMeasuredFrame)) {
            fail(minecraft, "GI visual probe current G6 field did not converge within 260 frames of torch placement");
            return;
        }
        GiLiveRuntime.FinalSnapshot snapshot = GiLiveRuntime.finalSnapshot();
        long deviceGeneration = GiLiveRuntime.deviceGeneration();
        if (!visualProbeCurrentExpectedReceipt(
                snapshot, deviceGeneration,
                this.visualProbePreTorchFieldGeneration,
                this.visualProbePreTorchSourceTick, config
        )) return;
        String cpuChainFailure = verifyVisualProbeCpuChain(minecraft, config);
        if (cpuChainFailure != null) {
            fail(minecraft, cpuChainFailure);
            return;
        }
        if (!recordVisualProbeBindingBaseline(minecraft, config, snapshot)) return;
        this.visualProbeReadyMeasuredFrame = this.measuredFrames;
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=GI_VISUAL_PROBE_READY route={} rig={} measured_frame={} field_generation={} source_tick={} ready_mask={} exact_bind=true all_cascades=true reflector={} source=on status=PASS",
                this.route.routeId(), config.rigId(), this.visualProbeReadyMeasuredFrame,
                snapshot.fieldGeneration(), snapshot.sourceTick(), snapshot.readyMask(), config.reflector()
        );
    }

    private boolean visualProbeCpuSemanticCoverageKnown(final Minecraft minecraft) {
        if (minecraft.level == null) return false;
        AdvancedLightRegistry registry = AdvancedLightRegistry.global();
        Object worldIdentity = registry.activeWorldIdentityForGi();
        if (worldIdentity != minecraft.level) return false;
        GiSemanticController controller = GiSemanticController.global();
        GiSemanticTransportFieldView field = controller.transportField(worldIdentity);
        GiSemanticFieldSnapshot semantic = controller.fieldSnapshot(worldIdentity);
        if (field == null || semantic == null || !field.world().equals(semantic.world())
                || field.clipmapGeneration() != semantic.clipmapGeneration()
                || field.paletteGeneration() != semantic.paletteGeneration()
                || field.contentGeneration() != semantic.contentGeneration()) {
            return false;
        }
        int torch = semantic.cellIndexForWorld(0, 80, 75, -112);
        int reflector = semantic.cellIndexForWorld(0, 84, 77, -110);
        int white = semantic.cellIndexForWorld(0, 82, 77, -110);
        int empty = semantic.cellIndexForWorld(0, 83, 77, -110);
        int baffle = semantic.cellIndexForWorld(0, 81, 76, -111);
        return visualProbeSemanticCellsKnown(
                torch, torch < 0 ? GiSemanticValidity.UNKNOWN : semantic.validity(torch),
                reflector, reflector < 0 ? GiSemanticValidity.UNKNOWN : semantic.validity(reflector),
                white, white < 0 ? GiSemanticValidity.UNKNOWN : semantic.validity(white),
                empty, empty < 0 ? GiSemanticValidity.UNKNOWN : semantic.validity(empty),
                baffle, baffle < 0 ? GiSemanticValidity.UNKNOWN : semantic.validity(baffle)
        );
    }

    private String visualProbeCpuCoverageSummary(final Minecraft minecraft) {
        if (minecraft.level == null) return "level=absent";
        Object worldIdentity = AdvancedLightRegistry.global().activeWorldIdentityForGi();
        if (worldIdentity != minecraft.level) return "world_identity=current_level_mismatch";
        GiSemanticFieldSnapshot semantic = GiSemanticController.global().fieldSnapshot(worldIdentity);
        if (semantic == null) return "semantic_snapshot=absent";
        return "generation=" + semantic.contentGeneration()
                + " origin=" + java.util.Arrays.toString(semantic.origins())
                + " torch=" + visualProbeSemanticCellSummary(semantic, 80, 75, -112)
                + " reflector=" + visualProbeSemanticCellSummary(semantic, 84, 77, -110)
                + " white=" + visualProbeSemanticCellSummary(semantic, 82, 77, -110)
                + " empty=" + visualProbeSemanticCellSummary(semantic, 83, 77, -110)
                + " baffle=" + visualProbeSemanticCellSummary(semantic, 81, 76, -111);
    }

    private static String visualProbeSemanticCellSummary(
            final GiSemanticFieldSnapshot semantic, final int x, final int y, final int z
    ) {
        int cell = semantic.cellIndexForWorld(0, x, y, z);
        return cell < 0 ? "outside" : cell + ":" + semantic.validity(cell);
    }

    static boolean visualProbeSemanticCellsKnown(
            final int torchIndex, final GiSemanticValidity torch,
            final int reflectorIndex, final GiSemanticValidity reflector,
            final int whiteIndex, final GiSemanticValidity white,
            final int emptyIndex, final GiSemanticValidity empty,
            final int baffleIndex, final GiSemanticValidity baffle
    ) {
        return knownSemanticCell(torchIndex, torch)
                && knownSemanticCell(reflectorIndex, reflector)
                && knownSemanticCell(whiteIndex, white)
                && knownSemanticCell(emptyIndex, empty)
                && knownSemanticCell(baffleIndex, baffle);
    }

    private static boolean knownSemanticCell(
            final int index, final GiSemanticValidity validity
    ) {
        return index >= 0 && validity != null && validity != GiSemanticValidity.UNKNOWN;
    }

    private boolean recordVisualProbeBindingBaseline(
            final Minecraft minecraft,
            final VisualProbeConfig config,
            final GiLiveRuntime.FinalSnapshot snapshot
    ) {
        if (snapshot == null || snapshot.terrainBindings() <= 0L
                || snapshot.terrainFieldBindings() <= 0L
                || snapshot.terrainBindings() != snapshot.terrainZeroBindings()
                + snapshot.terrainFieldBindings()
                || !visualProbeCurrentAllCascadeReceipt(snapshot, GiLiveRuntime.deviceGeneration())) {
            fail(minecraft, "GI visual probe readiness lacks a current field-binding baseline");
            return false;
        }
        this.visualProbeMotionBaselineBindings = snapshot.terrainBindings();
        this.visualProbeMotionBaselineZeroBindings = snapshot.terrainZeroBindings();
        this.visualProbeMotionBaselineFieldBindings = snapshot.terrainFieldBindings();
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=GI_VISUAL_PROBE_BINDING_BASELINE route={} rig={} measured_frame={} bindings={} zero_bindings={} field_bindings={} status=PASS",
                this.route.routeId(), config.rigId(), this.measuredFrames,
                snapshot.terrainBindings(), snapshot.terrainZeroBindings(),
                snapshot.terrainFieldBindings()
        );
        return true;
    }

    static boolean visualProbeBindingCountersPass(
            final long baselineZeroBindings,
            final long baselineFieldBindings,
            final long currentZeroBindings,
            final long currentFieldBindings,
            final long currentBindings,
            final boolean latestBindingUsable
    ) {
        return baselineZeroBindings >= 0L && baselineFieldBindings >= 0L
                && currentZeroBindings == baselineZeroBindings
                && currentFieldBindings > baselineFieldBindings
                && currentBindings == currentZeroBindings + currentFieldBindings
                && latestBindingUsable;
    }

    /**
     * Reads G3's C0 direct/geometry textures before testing G6. This makes a missing bounce
     * attributable: a zero red reflector here is a G3/source problem, not a transport or
     * receiver problem. Native blits into one preallocated shared buffer and this method never
     * waits for the GPU.
     */
    private void driveVisualProbeGpuDirectProbe(final Minecraft minecraft) {
        VisualProbeConfig config = this.route.visualProbe();
        if (config == null || !GiLiveRuntime.isRequested()
                || this.visualProbeGpuDirectProbeCompleted
                || this.visualProbeReadyMeasuredFrame < 0) {
            return;
        }
        MetalDevice device = MetalDevice.getInstance();
        if (device == null) {
            fail(minecraft, "GI visual probe G3 GPU direct probe has no Metal device");
            return;
        }
        if (this.visualProbeGpuDirectProbeDeadlineMeasuredFrame < 0) {
            this.visualProbeGpuDirectProbeDeadlineMeasuredFrame = this.measuredFrames
                    + VISUAL_PROBE_GPU_FIELD_TIMEOUT_FRAMES;
        }
        if (this.measuredFrames > this.visualProbeGpuDirectProbeDeadlineMeasuredFrame) {
            fail(minecraft, "GI visual probe G3 GPU direct probe exceeded "
                    + VISUAL_PROBE_GPU_FIELD_TIMEOUT_FRAMES + " presented frames");
            return;
        }
        if (this.visualProbeGpuDirectProbeRequestedMeasuredFrame < 0) {
            GiLiveRuntime.FinalSnapshot snapshot = GiLiveRuntime.finalSnapshot();
            if (!visualProbeCurrentExpectedReceipt(
                    snapshot, GiLiveRuntime.deviceGeneration(),
                    this.visualProbePreTorchFieldGeneration,
                    this.visualProbePreTorchSourceTick, config
            )) {
                return;
            }
            if (this.visualProbeGpuDirectProbeAttempts >= VISUAL_PROBE_GPU_FIELD_MAX_ATTEMPTS) {
                fail(minecraft, "GI visual probe G3 GPU direct probe exhausted "
                        + VISUAL_PROBE_GPU_FIELD_MAX_ATTEMPTS + " stale-retry attempts");
                return;
            }
            int status = device.beginGiDirectDebugProbe(
                    VISUAL_PROBE_GPU_DIRECT_WORLD_XS,
                    VISUAL_PROBE_GPU_DIRECT_WORLD_YS,
                    VISUAL_PROBE_GPU_DIRECT_WORLD_ZS
            );
            if (status == GiDirectSourceGpuResources.STATUS_BUSY
                    || status == GiDirectSourceGpuResources.STATUS_STALE) {
                return;
            }
            if (status != GiDirectSourceGpuResources.STATUS_OK) {
                fail(minecraft, "GI visual probe G3 GPU direct probe request failed: status=" + status);
                return;
            }
            this.visualProbeGpuDirectProbeAttempts++;
            this.visualProbeGpuDirectProbeRequestedMeasuredFrame = this.measuredFrames;
            return;
        }
        final GiDirectSourceGpuResources.DebugProbeCapture capture;
        try {
            capture = device.pollGiDirectDebugProbe();
        } catch (RuntimeException | LinkageError failure) {
            fail(minecraft, "GI visual probe G3 GPU direct probe poll failed: "
                    + failure.getClass().getSimpleName() + ": " + failure.getMessage());
            return;
        }
        if (capture == null) {
            int pollStatus = device.giDirectDebugProbeLastStatus();
            if (visualProbeGpuDirectProbeShouldRetry(
                    pollStatus, this.visualProbeGpuDirectProbeAttempts)) {
                this.visualProbeGpuDirectProbeRequestedMeasuredFrame = -1;
                return;
            }
            if (pollStatus != GiDirectSourceGpuResources.STATUS_BUSY) {
                fail(minecraft, "GI visual probe G3 GPU direct probe poll returned unexpected status="
                        + pollStatus);
            }
            return;
        }
        GiLiveRuntime.FinalSnapshot current = GiLiveRuntime.finalSnapshot();
        if (!visualProbeGpuDirectProbeMatchesCurrentReceipt(capture, current)) {
            this.visualProbeGpuDirectProbeRequestedMeasuredFrame = -1;
            return;
        }
        int latencyFrames = this.measuredFrames - this.visualProbeGpuDirectProbeRequestedMeasuredFrame;
        if (!visualProbeGpuDirectProbePasses(capture, config)) {
            fail(minecraft, "GI visual probe G3 GPU direct probe did not prove direct red source/geometry: "
                    + visualProbeGpuDirectProbeSummary(capture));
            return;
        }
        GiDirectSourceGpuResources.DebugProbeSample reflectorSample = capture.samples()[1];
        float[] strongestFace = reflectorSample.strongestFaceRgb();
        this.visualProbeIncidentRed = strongestFace[0];
        this.visualProbeIncidentGreen = strongestFace[1];
        this.visualProbeIncidentBlue = strongestFace[2];
        this.visualProbeGpuDirectProbeCompleted = true;
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=GI_VISUAL_PROBE_GPU_DIRECT route={} rig={} "
                        + "measured_frame={} requested_frame={} latency_frames={} identity={} "
                        + "red_direct={} red_dominates={} white=OCCLUDED baffle=SOLID empty=AIR "
                        + "reflector={} source={} {} status=PASS",
                this.route.routeId(), config.rigId(), this.measuredFrames,
                this.visualProbeGpuDirectProbeRequestedMeasuredFrame, latencyFrames,
                visualProbeGpuDirectProbeIdentity(capture), config.sourceEnabled(), config.sourceEnabled(),
                config.reflector(), config.sourceEnabled() ? "on" : "off",
                visualProbeGpuDirectProbeSamples(capture)
        );
    }

    static boolean visualProbeGpuDirectProbePasses(
            final GiDirectSourceGpuResources.DebugProbeCapture capture
    ) {
        return visualProbeGpuDirectProbePasses(capture, null);
    }

    static boolean visualProbeGpuDirectProbePasses(
            final GiDirectSourceGpuResources.DebugProbeCapture capture,
            final VisualProbeConfig config
    ) {
        return visualProbeGpuDirectProbePasses(capture, config == null || config.sourceEnabled());
    }

    static boolean visualProbeGpuDirectProbePasses(
            final GiDirectSourceGpuResources.DebugProbeCapture capture,
            final boolean sourceEnabled
    ) {
        if (capture == null || capture.sampleValidMask() != 0x7F || capture.samples().length != 7) {
            return false;
        }
        GiDirectSourceGpuResources.DebugProbeSample[] samples = capture.samples();
        for (int index = 0; index < samples.length; index++) {
            GiDirectSourceGpuResources.DebugProbeSample sample = samples[index];
            if (sample.worldX() != VISUAL_PROBE_GPU_DIRECT_WORLD_XS[index]
                    || sample.worldY() != VISUAL_PROBE_GPU_DIRECT_WORLD_YS[index]
                    || sample.worldZ() != VISUAL_PROBE_GPU_DIRECT_WORLD_ZS[index]
                    || sample.flags() != 1
                    || !directProbeSampleIsFinite(sample)
                    || (sample.geometryState() != GiDirectSourceGpuResources.GEOMETRY_EMPTY
                    && sample.geometryState() != GiDirectSourceGpuResources.GEOMETRY_CONTENT)) {
                return false;
            }
        }
        GiDirectSourceGpuResources.DebugProbeSample white = samples[0];
        GiDirectSourceGpuResources.DebugProbeSample red = samples[1];
        GiDirectSourceGpuResources.DebugProbeSample baffle = samples[2];
        GiDirectSourceGpuResources.DebugProbeSample empty = samples[3];
        boolean geometryPasses = white.geometryState() == GiDirectSourceGpuResources.GEOMETRY_CONTENT
                && red.geometryState() == GiDirectSourceGpuResources.GEOMETRY_CONTENT
                && baffle.geometryState() == GiDirectSourceGpuResources.GEOMETRY_CONTENT
                && empty.geometryState() == GiDirectSourceGpuResources.GEOMETRY_EMPTY
                // The white receiver is physically occluded from the torch.  A nonzero direct
                // term here would make a later red bounce result non-causal.
                && directProbeIsZero(white);
        if (!geometryPasses) return false;
        if (!sourceEnabled) {
            for (GiDirectSourceGpuResources.DebugProbeSample sample : samples) {
                if (!directProbeIsZero(sample)) return false;
            }
            return true;
        }
        return red.hasRedDominantFace();
    }

    private static boolean directProbeSampleIsFinite(
            final GiDirectSourceGpuResources.DebugProbeSample sample
    ) {
        return sample.directFacesAreFinite();
    }

    private static boolean directProbeIsZero(
            final GiDirectSourceGpuResources.DebugProbeSample sample
    ) {
        return sample.directFacesAreZero();
    }

    static boolean visualProbeGpuDirectProbeShouldRetry(final int status, final int attempts) {
        return status == GiDirectSourceGpuResources.STATUS_STALE
                && attempts > 0 && attempts < VISUAL_PROBE_GPU_FIELD_MAX_ATTEMPTS;
    }

    static boolean visualProbeGpuDirectProbeMatchesCurrentReceipt(
            final GiDirectSourceGpuResources.DebugProbeCapture capture,
            final GiLiveRuntime.FinalSnapshot snapshot,
            final long deviceGeneration,
            final long preTorchFieldGeneration,
            final long preTorchSourceTick
    ) {
        return visualProbeGpuDirectProbeMatchesCurrentReceipt(
                capture, snapshot, deviceGeneration, preTorchFieldGeneration,
                preTorchSourceTick, null
        );
    }

    static boolean visualProbeGpuDirectProbeMatchesCurrentReceipt(
            final GiDirectSourceGpuResources.DebugProbeCapture capture,
            final GiLiveRuntime.FinalSnapshot snapshot,
            final long deviceGeneration,
            final long preTorchFieldGeneration,
            final long preTorchSourceTick,
            final VisualProbeConfig config
    ) {
        return capture != null
                && capture.worldGeneration() > 0L
                && capture.clipmapGeneration() > 0L
                && capture.paletteGeneration() > 0L
                && capture.contentGeneration() > 0L
                && capture.staticSourceEpoch() > 0L
                && capture.environmentEpoch() > 0L
                && capture.nearOrigin().length == 3
                && snapshot != null
                && visualProbeCurrentExpectedReceipt(
                        snapshot, deviceGeneration, preTorchFieldGeneration, preTorchSourceTick, config
                );
    }

    private boolean visualProbeGpuDirectProbeMatchesCurrentReceipt(
            final GiDirectSourceGpuResources.DebugProbeCapture capture,
            final GiLiveRuntime.FinalSnapshot snapshot
    ) {
        return visualProbeGpuDirectProbeMatchesCurrentReceipt(
                capture, snapshot, GiLiveRuntime.deviceGeneration(),
                this.visualProbePreTorchFieldGeneration,
                this.visualProbePreTorchSourceTick,
                this.route.visualProbe()
        );
    }

    private static String visualProbeGpuDirectProbeIdentity(
            final GiDirectSourceGpuResources.DebugProbeCapture capture
    ) {
        return "world=" + capture.worldGeneration()
                + "/clipmap=" + capture.clipmapGeneration()
                + "/palette=" + capture.paletteGeneration()
                + "/content=" + capture.contentGeneration()
                + "/static=" + capture.staticSourceEpoch()
                + "/environment=" + capture.environmentEpoch()
                + "/origin=" + Arrays.toString(capture.nearOrigin())
                + "/valid=" + capture.sampleValidMask();
    }

    private static String visualProbeGpuDirectProbeSamples(
            final GiDirectSourceGpuResources.DebugProbeCapture capture
    ) {
        StringBuilder out = new StringBuilder(640);
        GiDirectSourceGpuResources.DebugProbeSample[] samples = capture.samples();
        for (int index = 0; index < samples.length; index++) {
            if (index != 0) out.append(' ');
            GiDirectSourceGpuResources.DebugProbeSample sample = samples[index];
            out.append("sample").append(index).append('@')
                    .append(sample.worldX()).append(',').append(sample.worldY()).append(',')
                    .append(sample.worldZ()).append("/local=")
                    .append(sample.localX()).append(',').append(sample.localY()).append(',')
                    .append(sample.localZ()).append("/faces=")
                    .append(sample.directFacesSummary())
                    .append("/geometry=").append(sample.geometryState())
                    .append("/flags=").append(sample.flags());
        }
        return out.toString();
    }

    private static String visualProbeGpuDirectProbeSummary(
            final GiDirectSourceGpuResources.DebugProbeCapture capture
    ) {
        return "identity=" + visualProbeGpuDirectProbeIdentity(capture)
                + " samples=" + visualProbeGpuDirectProbeSamples(capture);
    }

    /**
     * Asynchronously reads seven fixed G6 texels after the strict current post-torch receipt.
     * This is benchmark-only evidence: the request/poll pair never waits for GPU completion and
     * the immutable capture is consumed immediately on the render thread.
     */
    private void driveVisualProbeGpuFieldProbe(final Minecraft minecraft) {
        VisualProbeConfig config = this.route.visualProbe();
        if (config == null || !GiLiveRuntime.isRequested()
                || this.visualProbeGpuFieldProbeCompleted
                || this.visualProbeReadyMeasuredFrame < 0) {
            return;
        }
        MetalDevice device = MetalDevice.getInstance();
        if (device == null) {
            fail(minecraft, "GI visual probe G6 GPU field probe has no Metal device");
            return;
        }
        if (this.visualProbeGpuFieldProbeDeadlineMeasuredFrame < 0) {
            this.visualProbeGpuFieldProbeDeadlineMeasuredFrame = this.measuredFrames
                    + VISUAL_PROBE_GPU_FIELD_TIMEOUT_FRAMES;
        }
        if (this.measuredFrames > this.visualProbeGpuFieldProbeDeadlineMeasuredFrame) {
            fail(minecraft, "GI visual probe G6 GPU field probe exceeded "
                    + VISUAL_PROBE_GPU_FIELD_TIMEOUT_FRAMES + " presented frames");
            return;
        }
        if (this.visualProbeGpuFieldProbeRequestedMeasuredFrame < 0) {
            GiLiveRuntime.FinalSnapshot snapshot = GiLiveRuntime.finalSnapshot();
            if (!visualProbeCurrentExpectedReceipt(
                    snapshot, GiLiveRuntime.deviceGeneration(),
                    this.visualProbePreTorchFieldGeneration,
                    this.visualProbePreTorchSourceTick, config
            )) {
                // A STALE readback is permitted to wait for the successor's exact tuple. The
                // single wall-clock budget below still makes a non-converging successor fail.
                return;
            }
            if (this.visualProbeGpuFieldProbeAttempts >= VISUAL_PROBE_GPU_FIELD_MAX_ATTEMPTS) {
                fail(minecraft, "GI visual probe G6 GPU field probe exhausted "
                        + VISUAL_PROBE_GPU_FIELD_MAX_ATTEMPTS + " stale-retry attempts");
                return;
            }
            int status = device.beginGiLiveDebugProbe(
                    VISUAL_PROBE_GPU_FIELD_CASCADES,
                    VISUAL_PROBE_GPU_FIELD_WORLD_XS,
                    VISUAL_PROBE_GPU_FIELD_WORLD_YS,
                    VISUAL_PROBE_GPU_FIELD_WORLD_ZS
            );
            if (status == GiLiveLayout.STATUS_BUSY || status == GiLiveLayout.STATUS_STALE) {
                return;
            }
            if (status != GiLiveLayout.STATUS_OK) {
                fail(minecraft, "GI visual probe G6 GPU field probe request failed: status=" + status);
                return;
            }
            this.visualProbeGpuFieldProbeAttempts++;
            this.visualProbeGpuFieldProbeRequestedMeasuredFrame = this.measuredFrames;
            return;
        }
        final GiLiveGpuResources.DebugProbeCapture capture;
        try {
            capture = device.pollGiLiveDebugProbe();
        } catch (RuntimeException | LinkageError failure) {
            fail(minecraft, "GI visual probe G6 GPU field probe poll failed: "
                    + failure.getClass().getSimpleName() + ": " + failure.getMessage());
            return;
        }
        if (capture == null) {
            int pollStatus = device.giLiveDebugProbeLastStatus();
            if (visualProbeGpuFieldProbeShouldRetry(
                    pollStatus, this.visualProbeGpuFieldProbeAttempts
            )) {
                this.visualProbeGpuFieldProbeRequestedMeasuredFrame = -1;
                return;
            }
            if (pollStatus != GiLiveLayout.STATUS_BUSY) {
                fail(minecraft, "GI visual probe G6 GPU field probe poll returned unexpected status="
                        + pollStatus);
            }
            return;
        }
        int latencyFrames = this.measuredFrames - this.visualProbeGpuFieldProbeRequestedMeasuredFrame;
        if (!visualProbeGpuFieldProbePasses(
                capture, config,
                this.visualProbeReflectorAlbedoRed,
                this.visualProbeReflectorAlbedoGreen,
                this.visualProbeReflectorAlbedoBlue,
                this.visualProbeIncidentRed,
                this.visualProbeIncidentGreen,
                this.visualProbeIncidentBlue
        )) {
            fail(minecraft, "GI visual probe G6 GPU field probe did not prove sampleable colored bounce: "
                    + visualProbeGpuFieldProbeSummary(capture));
            return;
        }
        this.visualProbeGpuFieldProbeCompleted = true;
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=GI_VISUAL_PROBE_GPU_FIELD route={} rig={} "
                        + "measured_frame={} requested_frame={} latency_frames={} identity={} "
                        + "samples=7 c0_white_nonzero={} c0_red_nonzero={} "
                        + "expected_rgb={},{},{} measured_rgb={},{},{} "
                        + "baffle=DIAGNOSTIC sampleable=true reflector={} source={} {} status=PASS",
                this.route.routeId(), config.rigId(), this.measuredFrames,
                this.visualProbeGpuFieldProbeRequestedMeasuredFrame, latencyFrames,
                visualProbeGpuFieldProbeIdentity(capture),
                hasNonzeroSh(capture.samples()[1]),
                hasNonzeroSh(capture.samples()[3]),
                config.sourceEnabled() ? this.visualProbeReflectorAlbedoRed * this.visualProbeIncidentRed : 0.0F,
                config.sourceEnabled() ? this.visualProbeReflectorAlbedoGreen * this.visualProbeIncidentGreen : 0.0F,
                config.sourceEnabled() ? this.visualProbeReflectorAlbedoBlue * this.visualProbeIncidentBlue : 0.0F,
                capture.samples()[1].meanFaceChannel(0),
                capture.samples()[1].meanFaceChannel(1),
                capture.samples()[1].meanFaceChannel(2),
                config.reflector(),
                config.sourceEnabled() ? "on" : "off",
                visualProbeGpuFieldProbeSamples(capture)
        );
    }

    static boolean visualProbeGpuFieldProbePasses(
            final GiLiveGpuResources.DebugProbeCapture capture
    ) {
        return visualProbeGpuFieldProbePasses(capture, null);
    }

    static boolean visualProbeGpuFieldProbePasses(
            final GiLiveGpuResources.DebugProbeCapture capture,
            final VisualProbeConfig config
    ) {
        return config == null
                ? visualProbeGpuFieldProbePasses(capture, "red", true)
                : visualProbeGpuFieldProbePasses(capture, config.reflector(), config.sourceEnabled());
    }

    static boolean visualProbeGpuFieldProbePasses(
            final GiLiveGpuResources.DebugProbeCapture capture,
            final VisualProbeConfig config,
            final float albedoRed, final float albedoGreen, final float albedoBlue,
            final float incidentRed, final float incidentGreen, final float incidentBlue
    ) {
        return config != null && visualProbeGpuFieldProbePasses(
                capture, config.reflector(), config.sourceEnabled(),
                albedoRed, albedoGreen, albedoBlue,
                incidentRed, incidentGreen, incidentBlue
        );
    }

    static boolean visualProbeGpuFieldProbePasses(
            final GiLiveGpuResources.DebugProbeCapture capture,
            final String reflector,
            final boolean sourceEnabled
    ) {
        return visualProbeGpuFieldProbePasses(
                capture, reflector, sourceEnabled,
                "green".equals(reflector) ? 0.38F : "black".equals(reflector) ? 0.01F : 0.80F,
                "green".equals(reflector) ? 0.52F : "black".equals(reflector) ? 0.01F : 0.12F,
                "green".equals(reflector) ? 0.11F : "black".equals(reflector) ? 0.005F : 0.06F,
                1.0F, 0.26F, 0.035F
        );
    }

    static boolean visualProbeGpuFieldProbePasses(
            final GiLiveGpuResources.DebugProbeCapture capture,
            final String reflector,
            final boolean sourceEnabled,
            final float albedoRed, final float albedoGreen, final float albedoBlue,
            final float incidentRed, final float incidentGreen, final float incidentBlue
    ) {
        if (capture == null || capture.readyMask() != GiLiveLayout.READY_MASK_ALL
                || capture.receiverVisibleMask() != GiLiveLayout.READY_MASK_ALL
                || capture.sampleValidMask() != 0x7F) {
            return false;
        }
        GiLiveGpuResources.DebugProbeSample[] samples = capture.samples();
        if (samples.length != VISUAL_PROBE_GPU_FIELD_CASCADES.length) return false;
        for (int index = 0; index < samples.length; index++) {
            GiLiveGpuResources.DebugProbeSample sample = samples[index];
            if (sample.cascade() != VISUAL_PROBE_GPU_FIELD_CASCADES[index]
                    || sample.worldX() != VISUAL_PROBE_GPU_FIELD_WORLD_XS[index]
                    || sample.worldY() != VISUAL_PROBE_GPU_FIELD_WORLD_YS[index]
                    || sample.worldZ() != VISUAL_PROBE_GPU_FIELD_WORLD_ZS[index]
                    || sample.confidence() == 0 || sample.faceSupportMask() == 0
                    || !visualProbeAllShFinite(sample)) {
                return false;
            }
        }
        // G6 stores incident indirect radiance at the sampled surface.  The red
        // reflector is a G3 source control, not a G6 receiver that should itself
        // become red.  The exact open transfer ray terminates at white sample 1;
        // that raw L0 must therefore carry the reflector's red-dominant energy.
        // Samples 0 and 2 deliberately exercise adjacent geometry and may be
        // occluded by the conservative supercover rule.
        GiLiveGpuResources.DebugProbeSample receiver = samples[1];
        if (!sourceEnabled) {
            for (GiLiveGpuResources.DebugProbeSample sample : samples) {
                if (!visualProbeAllShExactlyZero(sample)) return false;
            }
            return true;
        }
        return switch (reflector) {
            case "red" -> hasNonzeroSh(receiver) && hasRedDominance(receiver)
                    && visualProbeExpectedBounceColorMatches(receiver,
                    albedoRed, albedoGreen, albedoBlue,
                    incidentRed, incidentGreen, incidentBlue, 0.24F);
            case "green" -> hasNonzeroSh(receiver)
                    && visualProbeExpectedBounceColorMatches(receiver,
                    albedoRed, albedoGreen, albedoBlue,
                    incidentRed, incidentGreen, incidentBlue, 0.24F);
            // Black concrete is a low-reflectance control, not an asserted perfect absorber.
            case "black" -> hasNonzeroSh(receiver) && visualProbeHasLowShEnergy(receiver)
                    && visualProbeExpectedBounceColorMatches(receiver,
                    albedoRed, albedoGreen, albedoBlue,
                    incidentRed, incidentGreen, incidentBlue, 0.24F);
            default -> false;
        };
    }

    static boolean visualProbeExpectedBounceColorMatches(
            final GiLiveGpuResources.DebugProbeSample receiver,
            final float albedoRed, final float albedoGreen, final float albedoBlue,
            final float incidentRed, final float incidentGreen, final float incidentBlue,
            final float maximumChannelFractionError
    ) {
        if (receiver == null || !Float.isFinite(maximumChannelFractionError)
                || maximumChannelFractionError < 0.0F
                || !finiteNonNegative(albedoRed) || !finiteNonNegative(albedoGreen)
                || !finiteNonNegative(albedoBlue) || !finiteNonNegative(incidentRed)
                || !finiteNonNegative(incidentGreen) || !finiteNonNegative(incidentBlue)) {
            return false;
        }
        float expectedRed = albedoRed * incidentRed;
        float expectedGreen = albedoGreen * incidentGreen;
        float expectedBlue = albedoBlue * incidentBlue;
        float expectedTotal = expectedRed + expectedGreen + expectedBlue;
        float[] sh = receiver.faceIrradiance();
        float measuredRed = receiver.meanFaceChannel(0);
        float measuredGreen = receiver.meanFaceChannel(1);
        float measuredBlue = receiver.meanFaceChannel(2);
        float measuredTotal = measuredRed + measuredGreen + measuredBlue;
        if (!Float.isFinite(expectedTotal) || expectedTotal <= 0.0F
                || !Float.isFinite(measuredTotal) || measuredTotal <= 0.0F) return false;
        return Math.abs(expectedRed / expectedTotal - measuredRed / measuredTotal)
                        <= maximumChannelFractionError
                && Math.abs(expectedGreen / expectedTotal - measuredGreen / measuredTotal)
                        <= maximumChannelFractionError
                && Math.abs(expectedBlue / expectedTotal - measuredBlue / measuredTotal)
                        <= maximumChannelFractionError;
    }

    private static boolean finiteNonNegative(final float value) {
        return Float.isFinite(value) && value >= 0.0F;
    }

    private static boolean visualProbeAllShExactlyZero(
            final GiLiveGpuResources.DebugProbeSample sample
    ) {
        for (float coefficient : sample.faceIrradiance()) {
            // All face irradiances are decoded from RGB9E5; zero is exactly representable.
            if (coefficient != 0.0F) return false;
        }
        return true;
    }

    private static boolean visualProbeAllShFinite(
            final GiLiveGpuResources.DebugProbeSample sample
    ) {
        for (float coefficient : sample.faceIrradiance()) {
            if (!Float.isFinite(coefficient)) return false;
        }
        return true;
    }

    private static boolean visualProbeHasLowShEnergy(
            final GiLiveGpuResources.DebugProbeSample sample
    ) {
        float maxAbs = 0.0F;
        for (float coefficient : sample.faceIrradiance()) {
            if (!Float.isFinite(coefficient)) return false;
            maxAbs = Math.max(maxAbs, Math.abs(coefficient));
        }
        return maxAbs <= 0.01F;
    }

    static boolean visualProbeGpuFieldProbeShouldRetry(final int status, final int attempts) {
        return status == GiLiveLayout.STATUS_STALE
                && attempts > 0 && attempts < VISUAL_PROBE_GPU_FIELD_MAX_ATTEMPTS;
    }

    private static boolean hasNonzeroSh(final GiLiveGpuResources.DebugProbeSample sample) {
        for (float coefficient : sample.faceIrradiance()) {
            if (coefficient != 0.0F) return true;
        }
        return false;
    }

    /** The mean face RGB terms are raw RGB9E5-decoded field values; no visual gain is applied here. */
    private static boolean hasRedDominance(final GiLiveGpuResources.DebugProbeSample sample) {
        float[] coefficients = sample.faceIrradiance();
        return sample.meanFaceChannel(0) > sample.meanFaceChannel(1)
                && sample.meanFaceChannel(0) > sample.meanFaceChannel(2);
    }

    private static String visualProbeGpuFieldProbeIdentity(
            final GiLiveGpuResources.DebugProbeCapture capture
    ) {
        return "world=" + capture.worldGeneration()
                + "/clipmap=" + capture.clipmapGeneration()
                + "/palette=" + capture.paletteGeneration()
                + "/content=" + capture.contentGeneration()
                + "/static=" + capture.staticSourceEpoch()
                + "/dynamic=" + capture.dynamicSourceEpoch()
                + "/environment=" + capture.environmentEpoch()
                + "/field=" + capture.fieldGeneration()
                + "/source=" + capture.sourceTick()
                + "/origins=" + Arrays.toString(capture.receiverOrigins())
                + "/ready=" + capture.readyMask()
                + "/receiver=" + capture.receiverVisibleMask()
                + "/valid=" + capture.sampleValidMask();
    }

    private static String visualProbeGpuFieldProbeSamples(
            final GiLiveGpuResources.DebugProbeCapture capture
    ) {
        StringBuilder out = new StringBuilder(768);
        GiLiveGpuResources.DebugProbeSample[] samples = capture.samples();
        for (int index = 0; index < samples.length; index++) {
            if (index != 0) out.append(' ');
            GiLiveGpuResources.DebugProbeSample sample = samples[index];
            float[] sh = sample.faceIrradiance();
            out.append("sample").append(index)
                    .append("=c").append(sample.cascade())
                    .append('@').append(sample.worldX()).append(',')
                    .append(sample.worldY()).append(',').append(sample.worldZ())
                    .append("/local=").append(sample.localX()).append(',')
                    .append(sample.localY()).append(',').append(sample.localZ())
                    .append("/flags=").append(sample.flags())
                    .append("/face_rgb=").append(Arrays.toString(sh))
                    .append("/confidence=").append(sample.confidence())
                    .append("/face_support_mask=").append(sample.faceSupportMask());
        }
        return out.toString();
    }

    private static String visualProbeGpuFieldProbeSummary(
            final GiLiveGpuResources.DebugProbeCapture capture
    ) {
        return "identity=" + visualProbeGpuFieldProbeIdentity(capture)
                + " samples=" + visualProbeGpuFieldProbeSamples(capture);
    }

    /**
     * Proves the exact post-torch CPU inputs consumed by G3/G6 before any visual claim is made.
     * This benchmark-only receipt executes once, after the authoritative G6 readiness barrier.
     */
    private String verifyVisualProbeCpuChain(
            final Minecraft minecraft,
            final VisualProbeConfig config
    ) {
        if (minecraft.level == null) return "GI visual probe CPU chain has no client level";
        AdvancedLightRegistry registry = AdvancedLightRegistry.global();
        Object worldIdentity = registry.activeWorldIdentityForGi();
        if (worldIdentity != minecraft.level) {
            return "GI visual probe CPU chain has a mismatched L3 world identity";
        }
        GiSemanticTransportFieldView field = GiSemanticController.global().transportField(
                worldIdentity
        );
        GiSemanticFieldSnapshot semantic = GiSemanticController.global().fieldSnapshot(
                worldIdentity
        );
        if (field == null || semantic == null || !field.world().equals(semantic.world())
                || field.clipmapGeneration() != semantic.clipmapGeneration()
                || field.paletteGeneration() != semantic.paletteGeneration()
                || field.contentGeneration() != semantic.contentGeneration()) {
            return "GI visual probe CPU chain lacks one coherent G2 field";
        }
        GiStaticSourceState staticState = registry.staticSourceStateForGi(
                field.world().dimensionId()
        );
        if (staticState == null
                || registry.activeWorldTokenForGi(
                worldIdentity, field.world().dimensionId()) == null
                || !registry.staticSourceIdentityMatchesForGi(
                staticState.world(), staticState.registryEpoch())) {
            return "GI visual probe CPU chain lacks one coherent G3 static-source epoch";
        }

        int reflectorBrick = GiDirectSourceLayout.brickIdForWorld(
                0, field.nearOriginX(), field.nearOriginY(), field.nearOriginZ(),
                84, 77, -110
        );
        if (reflectorBrick < 0) {
            return "GI visual probe red reflector is outside G3 cascade zero";
        }
        int minX = GiDirectSourceLayout.brickMinWorldBlock(
                0, field.nearOriginX(), GiDirectSourceLayout.brickX(reflectorBrick));
        int minY = GiDirectSourceLayout.brickMinWorldBlock(
                0, field.nearOriginY(), GiDirectSourceLayout.brickY(reflectorBrick));
        int minZ = GiDirectSourceLayout.brickMinWorldBlock(
                0, field.nearOriginZ(), GiDirectSourceLayout.brickZ(reflectorBrick));
        int span = GiDirectSourceLayout.BRICK_EDGE_CELLS
                * GiDirectSourceLayout.cellSizeBlocks(0);
        int selected = registry.copyStaticSourcesForGi(
                staticState.world(), minX, minY, minZ,
                (double) minX + span, (double) minY + span, (double) minZ + span,
                this.visualProbeStaticSourceScratch, 0,
                this.visualProbeStaticSourceScratch.length
        );
        AdvancedLight torch = null;
        for (int index = 0; index < selected; index++) {
            AdvancedLight source = this.visualProbeStaticSourceScratch[index];
            if (GiStaticSourceSnapshot.isStaticSource(source)
                    && source.emitsFromBlock(
                    config.torchEpoch().x(), config.torchEpoch().y(),
                    config.torchEpoch().z())) {
                torch = source;
                break;
            }
        }
        if (torch == null && config.sourceEnabled()) {
            return "GI visual probe G3 reflector brick does not contain the synchronized torch source";
        }
        if (torch != null && !config.sourceEnabled()) {
            return "GI visual source-off CPU chain found a hidden torch source in the reflector brick";
        }

        int[] origins = semantic.origins();
        short[] albedo = semantic.albedoRgb();
        short[] emission = semantic.emissionRgbIntensity();
        byte[] occupancy = semantic.occupancy();
        byte[] validity = semantic.validity();
        byte[] provenance = semantic.provenance();
        byte[] faces = semantic.faceWeights();
        byte[] coverage = semantic.knownCoverage();
        short[] materialIds = semantic.dominantMaterialIds();
        VisualProbeSemanticCell torchCell = visualProbeSemanticCell(
                semantic, 80, 75, -112, albedo, emission, occupancy, validity,
                provenance, faces, coverage, materialIds
        );
        VisualProbeSemanticCell redCell = visualProbeSemanticCell(
                semantic, 84, 77, -110, albedo, emission, occupancy, validity,
                provenance, faces, coverage, materialIds
        );
        VisualProbeSemanticCell whiteCell = visualProbeSemanticCell(
                semantic, 82, 77, -110, albedo, emission, occupancy, validity,
                provenance, faces, coverage, materialIds
        );
        VisualProbeSemanticCell emptyCell = visualProbeSemanticCell(
                semantic, 83, 77, -110, albedo, emission, occupancy, validity,
                provenance, faces, coverage, materialIds
        );
        VisualProbeSemanticCell baffleCell = visualProbeSemanticCell(
                semantic, 81, 76, -111, albedo, emission, occupancy, validity,
                provenance, faces, coverage, materialIds
        );
        if (torchCell == null || redCell == null || whiteCell == null
                || emptyCell == null || baffleCell == null) {
            return "GI visual probe CPU semantic cells left cascade zero";
        }
        boolean reflectorColorMatches = switch (config.reflector()) {
            case "red" -> redCell.albedoRed() > redCell.albedoGreen()
                    && redCell.albedoRed() > redCell.albedoBlue();
            case "green" -> redCell.albedoGreen() > redCell.albedoRed()
                    && redCell.albedoGreen() > redCell.albedoBlue();
            case "black" -> redCell.albedoRed() + redCell.albedoGreen() + redCell.albedoBlue() < 4096;
            default -> false;
        };
        boolean sourceStateMatches = config.sourceEnabled()
                ? torchCell.isContent()
                : torchCell.validity() == GiSemanticValidity.KNOWN_EMPTY
                && torchCell.emissionRed() == 0 && torchCell.emissionGreen() == 0
                && torchCell.emissionBlue() == 0 && selected == 0;
        if (!sourceStateMatches
                || !redCell.isContent() || redCell.occupancy() == 0
                || redCell.coverage() == 0 || !reflectorColorMatches
                || redCell.faceNegX() == 0
                || !whiteCell.isContent() || whiteCell.occupancy() == 0
                || whiteCell.coverage() == 0 || whiteCell.albedoRed() == 0
                || whiteCell.albedoGreen() == 0 || whiteCell.albedoBlue() == 0
                || whiteCell.facePosX() == 0
                || emptyCell.validity() != GiSemanticValidity.KNOWN_EMPTY
                || emptyCell.occupancy() != 0 || emptyCell.coverage() == 0
                || !baffleCell.isContent() || baffleCell.occupancy() == 0
                || baffleCell.coverage() == 0) {
            return "GI visual probe CPU semantic chain does not match the tracked one-bounce rig: "
                    + "torch=" + torchCell + " reflector=" + redCell + " white=" + whiteCell
                    + " empty=" + emptyCell + " baffle=" + baffleCell;
        }

        this.visualProbeReflectorAlbedoRed = redCell.albedoRed() / 65535.0F;
        this.visualProbeReflectorAlbedoGreen = redCell.albedoGreen() / 65535.0F;
        this.visualProbeReflectorAlbedoBlue = redCell.albedoBlue() / 65535.0F;

        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=GI_VISUAL_PROBE_CPU_CHAIN route={} rig={} "
                        + "g2_world={} g2_clipmap={} g2_palette={} g2_content={} "
                        + "c0_origin={},{},{} reflector_brick={} brick_aabb={},{},{}..{},{},{} "
                        + "selected_sources={} torch_id={} torch_position={},{},{} "
                        + "torch_radius={} torch_rgb={},{},{} torch_intensity={} "
                        + "torch_cell={} red_cell={} white_cell={} empty_cell={} "
                        + "baffle_cell={} status=PASS",
                this.route.routeId(), config.rigId(), semantic.world().worldGeneration(),
                semantic.clipmapGeneration(), semantic.paletteGeneration(),
                semantic.contentGeneration(), origins[0], origins[1], origins[2],
                reflectorBrick, minX, minY, minZ, minX + span, minY + span, minZ + span,
                selected, torch == null ? "none" : Long.toUnsignedString(torch.stableId()),
                torch == null ? 0.0 : torch.x(), torch == null ? 0.0 : torch.y(), torch == null ? 0.0 : torch.z(),
                torch == null ? 0.0 : torch.radius(), torch == null ? 0.0F : torch.red(),
                torch == null ? 0.0F : torch.green(), torch == null ? 0.0F : torch.blue(),
                torch == null ? 0.0F : torch.intensity(),
                torchCell, redCell, whiteCell, emptyCell, baffleCell
        );
        Arrays.fill(this.visualProbeStaticSourceScratch, 0, selected, null);
        return null;
    }

    private static Block visualProbeReflector(final VisualProbeConfig config) {
        return switch (config.reflector()) {
            case "red" -> visualProbeRed();
            case "green" -> visualProbeGreen();
            case "black" -> visualProbeBlack();
            default -> throw new IllegalArgumentException("unsupported GI visual reflector " + config.reflector());
        };
    }

    private static boolean visualProbeConfirmedSourceState(
            final Level level, final VisualProbeConfig config
    ) {
        return level != null && (config.sourceEnabled()
                ? level.getBlockState(config.torchEpoch().position()).is(Blocks.TORCH)
                : level.getBlockState(config.torchEpoch().position()).is(Blocks.AIR));
    }

    private static VisualProbeSemanticCell visualProbeSemanticCell(
            final GiSemanticFieldSnapshot semantic,
            final int worldX, final int worldY, final int worldZ,
            final short[] albedo, final short[] emission, final byte[] occupancy,
            final byte[] validity, final byte[] provenance, final byte[] faces,
            final byte[] coverage, final short[] materialIds
    ) {
        int cell = semantic.cellIndexForWorld(0, worldX, worldY, worldZ);
        if (cell < 0) return null;
        int albedoBase = cell * 3;
        int emissionBase = cell * 4;
        int faceBase = cell * 6;
        return new VisualProbeSemanticCell(
                cell,
                GiSemanticValidity.fromAbiId(Byte.toUnsignedInt(validity[cell])),
                Byte.toUnsignedInt(occupancy[cell]), Byte.toUnsignedInt(coverage[cell]),
                Short.toUnsignedInt(materialIds[cell]), Byte.toUnsignedInt(provenance[cell]),
                Short.toUnsignedInt(albedo[albedoBase]),
                Short.toUnsignedInt(albedo[albedoBase + 1]),
                Short.toUnsignedInt(albedo[albedoBase + 2]),
                Short.toUnsignedInt(emission[emissionBase]),
                Short.toUnsignedInt(emission[emissionBase + 1]),
                Short.toUnsignedInt(emission[emissionBase + 2]),
                Short.toUnsignedInt(emission[emissionBase + 3]),
                Byte.toUnsignedInt(faces[faceBase]), Byte.toUnsignedInt(faces[faceBase + 1]),
                Byte.toUnsignedInt(faces[faceBase + 2]), Byte.toUnsignedInt(faces[faceBase + 3]),
                Byte.toUnsignedInt(faces[faceBase + 4]), Byte.toUnsignedInt(faces[faceBase + 5])
        );
    }

    private record VisualProbeSemanticCell(
            int index,
            GiSemanticValidity validity,
            int occupancy,
            int coverage,
            int materialId,
            int provenance,
            int albedoRed,
            int albedoGreen,
            int albedoBlue,
            int emissionRed,
            int emissionGreen,
            int emissionBlue,
            int emissionIntensity,
            int faceNegX,
            int facePosX,
            int faceNegY,
            int facePosY,
            int faceNegZ,
            int facePosZ
    ) {
        private boolean isContent() {
            return this.validity == GiSemanticValidity.KNOWN_CONTENT;
        }
    }

    static boolean visualProbeCurrentAllCascadeReceipt(
            final GiLiveRuntime.FinalSnapshot snapshot,
            final long deviceGeneration
    ) {
        return GiLiveRuntime.admissionState() == GiLiveRuntime.AdmissionState.READY
                && GiLiveRuntime.finalReceiptIsCurrent(snapshot, deviceGeneration)
                && snapshot.readyMask() == 7
                && !snapshot.buildInFlight()
                && snapshot.staleRejects() == 0L
                && snapshot.rejectedCount() == 0L
                && snapshot.latestTerrainExactMaskNonzero()
                && snapshot.latestTerrainVisibleMask() == GiLiveLayout.READY_MASK_ALL
                && snapshot.latestTerrainReadyMask() == 7
                && snapshot.latestTerrainFieldGeneration() == snapshot.fieldGeneration()
                && snapshot.latestTerrainSourceTick() == snapshot.sourceTick();
    }

    static boolean visualProbeCurrentPostTorchReceipt(
            final GiLiveRuntime.FinalSnapshot snapshot,
            final long deviceGeneration,
            final long preTorchFieldGeneration,
            final long preTorchSourceTick
    ) {
        return preTorchFieldGeneration > 0L && preTorchSourceTick >= 0L
                && visualProbeCurrentAllCascadeReceipt(snapshot, deviceGeneration)
                && (snapshot.fieldGeneration() > preTorchFieldGeneration
                || snapshot.sourceTick() > preTorchSourceTick);
    }

    private static boolean visualProbeCurrentExpectedReceipt(
            final GiLiveRuntime.FinalSnapshot snapshot,
            final long deviceGeneration,
            final long preTorchFieldGeneration,
            final long preTorchSourceTick,
            final VisualProbeConfig config
    ) {
        return config == null
                ? visualProbeCurrentPostTorchReceipt(
                snapshot, deviceGeneration, preTorchFieldGeneration, preTorchSourceTick
                )
                : visualProbeCurrentAllCascadeReceipt(snapshot, deviceGeneration)
                && (!config.sourceEnabled() || (preTorchFieldGeneration > 0L
                && preTorchSourceTick >= 0L
                && (snapshot.fieldGeneration() > preTorchFieldGeneration
                || snapshot.sourceTick() > preTorchSourceTick)));
    }

    /**
     * A moving capture may observe the post-torch field through a compatible remapped receiver
     * while its authoritative successor is still rebuilding. Readiness was already proven before
     * motion; require the bind-time all-cascade tuple here so an honest retained frame is captured
     * instead of either aborting or weakening the initial torch-update barrier.
     */
    static boolean visualProbePostTorchContinuityReceipt(
            final GiLiveRuntime.FinalSnapshot snapshot,
            final long deviceGeneration,
            final long preTorchFieldGeneration,
            final long preTorchSourceTick
    ) {
        return preTorchFieldGeneration > 0L && preTorchSourceTick >= 0L
                && GiLiveRuntime.admissionState() == GiLiveRuntime.AdmissionState.READY
                && GiLiveRuntime.latestTerrainAllCascadeBindingIsUsable(
                snapshot, deviceGeneration)
                && (snapshot.fieldGeneration() > preTorchFieldGeneration
                || snapshot.sourceTick() > preTorchSourceTick);
    }

    static boolean visualProbeReadinessDeadlineExpired(
            final int measuredFrame,
            final int torchAppliedMeasuredFrame
    ) {
        return measuredFrame > torchAppliedMeasuredFrame + VISUAL_PROBE_READY_TIMEOUT_FRAMES;
    }

    /** The source-off visual arm confirms AIR and deliberately causes no world mutation. */
    static boolean visualProbeAirNegativeControl(
            final boolean visualProbeEnabled, final boolean sourceEnabled
    ) {
        return visualProbeEnabled && !sourceEnabled;
    }

    private void beginTorchEpoch(
            final Minecraft minecraft,
            final TorchEpochConfig config
    ) {
        if (this.route.visualProbe() != null && GiLiveRuntime.isRequested()) {
            GiLiveRuntime.FinalSnapshot baseline = GiLiveRuntime.finalSnapshot();
            if (!visualProbeCurrentAllCascadeReceipt(baseline, GiLiveRuntime.deviceGeneration())) {
                fail(minecraft, "GI visual probe requires a current all-cascade G6 receipt before torch placement");
                return;
            }
            this.visualProbePreTorchFieldGeneration = baseline.fieldGeneration();
            this.visualProbePreTorchSourceTick = baseline.sourceTick();
        }
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) {
            fail(minecraft, "TORCH_EPOCH requires an integrated singleplayer server");
            return;
        }
        if (!this.torchEpochServerTaskPending.compareAndSet(false, true)) {
            fail(minecraft, "TORCH_EPOCH server task was already pending");
            return;
        }

        this.torchEpochRequested = true;
        this.torchEpochToken = ++this.nextTorchEpochToken;
        VisualProbeConfig visual = this.route.visualProbe();
        boolean airNegativeControl = visualProbeAirNegativeControl(
                visual != null, visual == null || visual.sourceEnabled()
        );
        if (!airNegativeControl) {
            TorchEpochTelemetry.begin(this.torchEpochToken);
            SodiumRelightOracle.beginObservation(this.torchEpochToken);
            SodiumRelightFastPath.beginObservation(this.torchEpochToken);
        }
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=TORCH_EPOCH_BEGIN route={} position={},{},{} measured_frame={} observation_frames={}",
                this.route.routeId(),
                config.x(),
                config.y(),
                config.z(),
                this.measuredFrames,
                config.observationFrames()
        );
        try {
            long token = this.torchEpochToken;
            server.executeIfPossible(() -> {
                try {
                    this.torchEpochFailure = applyTorchEpoch(server, config);
                } catch (RuntimeException exception) {
                    this.torchEpochFailure = "TORCH_EPOCH server task failed: "
                            + exception.getClass().getSimpleName();
                    Metallum.LOGGER.error(
                            "METALLUM_BENCHMARK TORCH_EPOCH server task failed",
                            exception
                    );
                } finally {
                    this.completedTorchEpochToken = token;
                    this.torchEpochServerTaskPending.set(false);
                }
            });
        } catch (RuntimeException exception) {
            this.torchEpochServerTaskPending.set(false);
            this.torchEpochFailure = "could not submit TORCH_EPOCH server task: "
                    + exception.getClass().getSimpleName();
            Metallum.LOGGER.error(
                    "METALLUM_BENCHMARK TORCH_EPOCH task submission failed",
                    exception
            );
        }
    }

    private String applyTorchEpoch(
            final IntegratedServer server,
            final TorchEpochConfig config
    ) {
        ServerLevel level = server.getLevel(this.route.dimension());
        if (level == null) {
            return "TORCH_EPOCH benchmark dimension is unavailable";
        }
        BlockPos position = config.position();
        level.getChunkSource().getChunk(
                SectionPos.blockToSectionCoord(position.getX()),
                SectionPos.blockToSectionCoord(position.getZ()),
                ChunkStatus.FULL,
                true
        );
        if (!level.getBlockState(position).is(Blocks.AIR)) {
            return "TORCH_EPOCH initial block is not air";
        }
        if (!level.getBlockState(position.below()).is(Blocks.GRASS_BLOCK)) {
            return "TORCH_EPOCH support block is not grass_block";
        }
        VisualProbeConfig visual = this.route.visualProbe();
        if (visual != null && !visual.sourceEnabled()) {
            return level.getBlockState(position).is(Blocks.AIR)
                    ? null : "GI visual source-off marker found a non-air source cell";
        }
        var torch = Blocks.TORCH.defaultBlockState();
        if (!torch.canSurvive(level, position)) {
            return "TORCH_EPOCH torch cannot survive at the tracked position";
        }
        if (!level.setBlock(position, torch, Block.UPDATE_ALL)) {
            return "TORCH_EPOCH server rejected the torch placement";
        }
        if (!level.getBlockState(position).is(Blocks.TORCH)) {
            return "TORCH_EPOCH server state did not become torch";
        }
        return null;
    }

    private void pollTorchEpoch(
            final Minecraft minecraft,
            final TorchEpochConfig config
    ) {
        if (this.torchEpochFailure != null) {
            fail(minecraft, this.torchEpochFailure);
            return;
        }
        if (this.torchEpochServerTaskPending.get()
                || this.completedTorchEpochToken < this.torchEpochToken) {
            return;
        }
        this.torchEpochAppliedLogged = true;
        this.torchEpochAppliedMeasuredFrame = this.measuredFrames;
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=TORCH_EPOCH_APPLIED route={} position={},{},{} measured_frame={} requested_frame={} source_state={} reflector={}",
                this.route.routeId(),
                config.x(),
                config.y(),
                config.z(),
                this.torchEpochAppliedMeasuredFrame,
                config.applyAfterMeasuredFrames(),
                this.route.visualProbe() == null ? "torch" : this.route.visualProbe().sourceEnabled() ? "torch" : "air-confirmed",
                this.route.visualProbe() == null ? "none" : this.route.visualProbe().reflector()
        );
    }

    private void beginTorchEpochRemoval(
            final Minecraft minecraft,
            final TorchEpochConfig config
    ) {
        VisualProbeConfig visual = this.route.visualProbe();
        if (visual != null && !visual.sourceEnabled()) {
            if (minecraft.level == null || !minecraft.level.getBlockState(config.position()).is(Blocks.AIR)) {
                fail(minecraft, "GI visual source-off removal marker found a non-air source cell");
                return;
            }
            this.torchEpochRemovalRequested = true;
            this.torchEpochRemovalToken = ++this.nextTorchEpochToken;
            this.completedTorchEpochToken = this.torchEpochRemovalToken;
            this.torchEpochRemovedLogged = true;
            this.torchEpochRemovedMeasuredFrame = this.measuredFrames;
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=TORCH_EPOCH_REMOVED route={} position={},{},{} measured_frame={} requested_frame={} source_state=air-confirmed reflector={}",
                    this.route.routeId(), config.x(), config.y(), config.z(),
                    this.torchEpochRemovedMeasuredFrame, config.removeAfterMeasuredFrames(), visual.reflector()
            );
            return;
        }
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) {
            fail(minecraft, "TORCH_TOGGLE requires an integrated singleplayer server");
            return;
        }
        if (!this.torchEpochAppliedLogged
                || this.torchEpochServerTaskPending.get()
                || this.routeServerTaskPending.get()
                || this.survivalGuardTaskPending.get()
                || this.completedTorchEpochToken < this.torchEpochToken) {
            fail(minecraft, "TORCH_TOGGLE placement server task was not idle before removal");
            return;
        }
        if (!minecraft.level.getBlockState(config.position()).is(Blocks.TORCH)) {
            fail(minecraft, "TORCH_TOGGLE client did not receive the torch before removal");
            return;
        }
        if (!minecraft.levelRenderer.hasRenderedAllSections()) {
            fail(minecraft, "TORCH_TOGGLE first terrain refresh did not drain before removal");
            return;
        }
        if (!this.torchEpochServerTaskPending.compareAndSet(false, true)) {
            fail(minecraft, "TORCH_TOGGLE removal server task was already pending");
            return;
        }

        this.torchEpochRemovalRequested = true;
        this.torchEpochRemovalToken = ++this.nextTorchEpochToken;
        try {
            long token = this.torchEpochRemovalToken;
            server.executeIfPossible(() -> {
                try {
                    this.torchEpochFailure = removeTorchEpoch(server, config);
                } catch (RuntimeException exception) {
                    this.torchEpochFailure = "TORCH_TOGGLE removal server task failed: "
                            + exception.getClass().getSimpleName();
                    Metallum.LOGGER.error(
                            "METALLUM_BENCHMARK TORCH_TOGGLE removal server task failed",
                            exception
                    );
                } finally {
                    this.completedTorchEpochToken = token;
                    this.torchEpochServerTaskPending.set(false);
                }
            });
        } catch (RuntimeException exception) {
            this.torchEpochServerTaskPending.set(false);
            this.torchEpochFailure = "could not submit TORCH_TOGGLE removal server task: "
                    + exception.getClass().getSimpleName();
            Metallum.LOGGER.error(
                    "METALLUM_BENCHMARK TORCH_TOGGLE removal task submission failed",
                    exception
            );
        }
    }

    private String removeTorchEpoch(
            final IntegratedServer server,
            final TorchEpochConfig config
    ) {
        ServerLevel level = server.getLevel(this.route.dimension());
        if (level == null) {
            return "TORCH_TOGGLE benchmark dimension is unavailable";
        }
        BlockPos position = config.position();
        level.getChunkSource().getChunk(
                SectionPos.blockToSectionCoord(position.getX()),
                SectionPos.blockToSectionCoord(position.getZ()),
                ChunkStatus.FULL,
                true
        );
        if (!level.getBlockState(position).is(Blocks.TORCH)) {
            return "TORCH_TOGGLE server block was not torch before removal";
        }
        if (!level.getBlockState(position.below()).is(Blocks.GRASS_BLOCK)) {
            return "TORCH_TOGGLE support block is not grass_block before removal";
        }
        if (!level.setBlock(position, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL)) {
            return "TORCH_TOGGLE server rejected the torch removal";
        }
        if (!level.getBlockState(position).is(Blocks.AIR)) {
            return "TORCH_TOGGLE server state did not return to air";
        }
        return null;
    }

    private void pollTorchEpochRemoval(
            final Minecraft minecraft,
            final TorchEpochConfig config
    ) {
        if (this.torchEpochFailure != null) {
            fail(minecraft, this.torchEpochFailure);
            return;
        }
        if (this.torchEpochServerTaskPending.get()
                || this.completedTorchEpochToken < this.torchEpochRemovalToken) {
            return;
        }
        this.torchEpochRemovedLogged = true;
        this.torchEpochRemovedMeasuredFrame = this.measuredFrames;
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=TORCH_EPOCH_REMOVED route={} position={},{},{} measured_frame={} requested_frame={}",
                this.route.routeId(),
                config.x(),
                config.y(),
                config.z(),
                this.torchEpochRemovedMeasuredFrame,
                config.removeAfterMeasuredFrames()
        );
    }

    private void finishTorchEpoch(
            final Minecraft minecraft,
            final TorchEpochConfig config
    ) {
        if (config.removesTorch()) {
            if (this.torchEpochServerTaskPending.get()
                    || !this.torchEpochRemovalRequested
                    || this.completedTorchEpochToken < this.torchEpochRemovalToken
                    || !this.torchEpochRemovedLogged) {
                fail(minecraft, "TORCH_TOGGLE removal did not complete inside its observation window");
                return;
            }
            if (!minecraft.level.getBlockState(config.position()).is(Blocks.AIR)) {
                fail(minecraft, "TORCH_TOGGLE client final block did not return to air");
                return;
            }
        } else {
            if (this.torchEpochServerTaskPending.get()
                    || this.completedTorchEpochToken < this.torchEpochToken
                    || !this.torchEpochAppliedLogged) {
                fail(minecraft, "TORCH_EPOCH placement did not complete inside its observation window");
                return;
            }
            VisualProbeConfig visual = this.route.visualProbe();
            if (visual != null && !visual.sourceEnabled()) {
                if (!minecraft.level.getBlockState(config.position()).is(Blocks.AIR)) {
                    fail(minecraft, "GI visual source-off route did not retain air through its observation window");
                    return;
                }
            } else if (!minecraft.level.getBlockState(config.position()).is(Blocks.TORCH)) {
                fail(minecraft, "TORCH_EPOCH client did not receive the torch state");
                return;
            }
        }
        VisualProbeConfig visual = this.route.visualProbe();
        boolean airNegativeControl = visualProbeAirNegativeControl(
                visual != null, visual == null || visual.sourceEnabled()
        );
        if (airNegativeControl) {
            if (minecraft.level == null
                    || !minecraft.level.getBlockState(config.position()).is(Blocks.AIR)) {
                fail(minecraft, "GI visual source-off control did not retain AIR through its observation window");
                return;
            }
            // This arm is a negative control, not a failed positive torch epoch. Nothing changed
            // in the world, so discard any incidental counters and report that no rebuild was
            // expected instead of requiring a fabricated mesh lifecycle.
            TorchEpochTelemetry.abort();
            SodiumRelightOracle.abortObservation();
            SodiumRelightFastPath.abortObservation();
            this.torchEpochFinished = true;
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=TORCH_EPOCH_PASS_NO_SOURCE_MUTATION route={} position={},{},{} measured_frame={} requested_frame={} source_state=air-confirmed world_mutation=false rebuild_expected=false mutation_telemetry_started=false status=PASS",
                    this.route.routeId(), config.x(), config.y(), config.z(), this.measuredFrames,
                    config.endMeasuredFrame()
            );
            return;
        }
        if (!minecraft.levelRenderer.hasRenderedAllSections()) {
            fail(minecraft, "TORCH_EPOCH terrain rebuild queue did not drain");
            return;
        }

        TorchEpochTelemetry.Snapshot snapshot = TorchEpochTelemetry.end();
        SodiumRelightOracle.Snapshot relightOracle = SodiumRelightOracle.endObservation();
        SodiumRelightFastPath.Snapshot relightFast = SodiumRelightFastPath.endObservation();
        long targetSectionKey = SectionPos.asLong(
                SectionPos.blockToSectionCoord(config.x()),
                SectionPos.blockToSectionCoord(config.y()),
                SectionPos.blockToSectionCoord(config.z())
        );
        boolean targetSectionProducedOutput = TorchEpochTelemetry.wasBuildOutput(targetSectionKey);
        boolean targetSectionRefreshedInPlace = TorchEpochTelemetry.wasInPlaceGeometryRefreshed(targetSectionKey);
        boolean targetSectionCompactLightPatched = TorchEpochTelemetry.wasCompactLightPatched(targetSectionKey);
        SodiumLightSidecar.Snapshot sidecar = SodiumLightSidecar.snapshot();
        SodiumTerrainLightPatch.Snapshot lightPatch = SodiumTerrainLightPatch.snapshot();
        SodiumTerrainStaticShadow.Snapshot shadow = lightPatch.shadow();
        long submittedGeometryBytes = snapshot.acceptedGeometryPayloadBytes()
                - snapshot.geometryBytesElided();
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=TORCH_EPOCH_COUNTERS epoch={} requests={}/{} light_requests={} geometry_or_unknown_requests={} unique_light_sections={} unique_geometry_or_unknown_sections={} light_only_sections={} mixed_cause_sections={} light_scope_mismatches={} light_scope_failures={} tasks={}/{} outputs={}/{} accepted_mesh_payload_bytes={} queue={}/{} busy={}/{} pending_results={}/{} max_pending_age_ns={} errors={} overflow={}",
                snapshot.epochId(),
                snapshot.rebuildRequestCount(),
                snapshot.uniqueRebuildRequestSections(),
                snapshot.lightRebuildRequestCount(),
                snapshot.geometryOrUnknownRebuildRequestCount(),
                snapshot.uniqueLightRebuildRequestSections(),
                snapshot.uniqueGeometryOrUnknownRebuildRequestSections(),
                snapshot.lightOnlyRebuildSections(),
                snapshot.mixedRebuildCauseSections(),
                snapshot.lightScopeMismatchCount(),
                snapshot.lightScopeFailureCount(),
                snapshot.rebuildTaskCount(),
                snapshot.uniqueRebuildTaskSections(),
                snapshot.buildOutputCount(),
                snapshot.uniqueBuildOutputSections(),
                snapshot.acceptedMeshPayloadBytes(),
                snapshot.maximumBuilderQueueDepth(),
                snapshot.finalBuilderQueueDepth(),
                snapshot.maximumBusyWorkerCount(),
                snapshot.finalBusyWorkerCount(),
                snapshot.maximumPendingResultCount(),
                snapshot.finalPendingResultCount(),
                snapshot.maximumPendingAgeNanos(),
                snapshot.errorCount(),
                snapshot.overflowCount()
        );
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=TORCH_EPOCH_SIDECAR epoch={} configured={} active={} accepted_geometry_payload_bytes={} in_place_outputs={} unique_in_place_sections={} in_place_geometry_bytes={} in_place_mesh_commands={} full_upload_geometry_bytes={} target_section_output={} target_section_in_place={} produced_bytes={} uploaded_bytes={} upload_commands={} resize_copy_bytes={} resize_copy_commands={} telemetry_fallbacks={} companions={} live_geometry_bytes={} live_sidecar_bytes={} peak_sidecar_bytes={} patched_pipelines={} runtime_fallbacks={}",
                snapshot.epochId(),
                sidecar.configured(),
                sidecar.runtimeActive(),
                snapshot.acceptedGeometryPayloadBytes(),
                snapshot.inPlaceGeometryRefreshOutputs(),
                snapshot.uniqueInPlaceGeometryRefreshSections(),
                snapshot.inPlaceGeometryRefreshBytes(),
                snapshot.inPlaceGeometryRefreshMeshCommands(),
                submittedGeometryBytes,
                targetSectionProducedOutput,
                targetSectionRefreshedInPlace,
                snapshot.sidecarProducedBytes(),
                snapshot.sidecarUploadedBytes(),
                snapshot.sidecarUploadCommands(),
                snapshot.sidecarResizeCopyBytes(),
                snapshot.sidecarResizeCopyCommands(),
                snapshot.sidecarFallbackCount(),
                sidecar.companionCount(),
                sidecar.liveGeometryBytes(),
                sidecar.liveSidecarBytes(),
                sidecar.peakSidecarBytes(),
                sidecar.patchedPipelineCount(),
                sidecar.fallbackCount()
        );
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=TORCH_EPOCH_LIGHT_PATCH epoch={} configured={} active={} compact_outputs={} unique_compact_sections={} geometry_bytes_elided={} geometry_mesh_commands_elided={} submitted_geometry_bytes={} native_dispatches={} native_mesh_commands={} local_fallbacks={} runtime_fallbacks={} target_section_compact={} shadow_capacity_bytes={} shadow_live_bytes={} shadow_peak_bytes={} resident_shadows={} shadow_evictions={} shadow_rejected_captures={}",
                snapshot.epochId(),
                lightPatch.configured(),
                lightPatch.runtimeActive(),
                snapshot.compactLightPatchOutputs(),
                snapshot.uniqueCompactLightPatchSections(),
                snapshot.geometryBytesElided(),
                snapshot.geometryMeshCommandsElided(),
                submittedGeometryBytes,
                snapshot.nativeLightPatchDispatches(),
                snapshot.nativeLightPatchMeshCommands(),
                snapshot.compactLightPatchFallbackCount(),
                lightPatch.fallbackCount(),
                targetSectionCompactLightPatched,
                shadow.capacityBytes(),
                shadow.liveBytes(),
                shadow.peakBytes(),
                shadow.residentShadows(),
                shadow.evictionCount(),
                shadow.rejectedCaptureCount()
        );
        SodiumRelightPlanCache.Snapshot relightCache = relightOracle.planCache();
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=TORCH_EPOCH_RELIGHT_ORACLE epoch={} configured={} active={} tasks={} light_only_tasks={} captured_plans={} captured_quads={} replay_attempts={} replay_matches={} mismatched_tasks={} byte_mismatches={} static_shadow_mismatches={} static_shadow_rejections={} rejected_tasks={} scope_failures={} stale_candidates={} discarded_candidates={} published_candidates={} errors={} skipped_full_remeshes={} cache_capacity_bytes={} cache_live_bytes={} cache_peak_bytes={} resident_plans={} pinned_leases={} cache_evictions={} oversized_rejections={} pinned_pressure_rejections={}",
                relightOracle.epochId(),
                relightOracle.configured(),
                relightOracle.active(),
                relightOracle.tasks(),
                relightOracle.lightOnlyTasks(),
                relightOracle.capturedPlans(),
                relightOracle.capturedQuads(),
                relightOracle.replayAttempts(),
                relightOracle.replayMatches(),
                relightOracle.mismatchedTasks(),
                relightOracle.byteMismatches(),
                relightOracle.staticShadowMismatches(),
                relightOracle.staticShadowRejections(),
                relightOracle.rejectedTasks(),
                relightOracle.scopeFailures(),
                relightOracle.staleCandidates(),
                relightOracle.discardedCandidates(),
                relightOracle.publishedCandidates(),
                relightOracle.errors(),
                relightOracle.skippedFullRemeshes(),
                relightCache.capacityBytes(),
                relightCache.liveBytes(),
                relightCache.peakBytes(),
                relightCache.residentPlans(),
                relightCache.pinnedLeases(),
                relightCache.evictionCount(),
                relightCache.oversizedRejectionCount(),
                relightCache.pinnedPressureRejectionCount()
        );
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=TORCH_EPOCH_RELIGHT_FAST epoch={} configured={} active={} decisions={} created_outputs={} fallback_to_original={} cancelled={} original_calls={} accepted_outputs={} stale_or_disposed={} compact_commits={} full_upload_commits={} forced_rebuilds={} generation_mismatches={} topology_fallbacks={} replay_fallbacks={} reconstruction_fallbacks={} created_geometry_bytes={} errors={}",
                relightFast.epochId(),
                relightFast.configured(),
                relightFast.active(),
                relightFast.taskDecisions(),
                relightFast.fastOutputsCreated(),
                relightFast.fallbackToOriginal(),
                relightFast.cancelledTasks(),
                relightFast.originalCalls(),
                relightFast.acceptedOutputs(),
                relightFast.staleOrDisposedOutputs(),
                relightFast.compactCommits(),
                relightFast.fullUploadCommits(),
                relightFast.forcedRebuilds(),
                relightFast.generationMismatches(),
                relightFast.topologyFallbacks(),
                relightFast.replayFallbacks(),
                relightFast.reconstructionFallbacks(),
                relightFast.createdGeometryBytes(),
                relightFast.errors()
        );
        if (snapshot.epochId() != this.torchEpochToken) {
            fail(minecraft, "TORCH_EPOCH telemetry epoch identity changed");
            return;
        }
        if (snapshot.errorCount() != 0L || snapshot.overflowCount() != 0L) {
            fail(minecraft, "TORCH_EPOCH telemetry reported an error or overflow");
            return;
        }
        if (relightOracle.configured()) {
            if (!relightOracle.active()
                    || relightOracle.epochId() != this.torchEpochToken
                    || relightOracle.tasks() <= 0L
                    || relightOracle.lightOnlyTasks() <= 0L
                    || relightOracle.capturedPlans() <= 0L
                    || relightOracle.capturedQuads() <= 0L
                    || relightOracle.replayAttempts() <= 0L
                    || relightOracle.replayMatches() <= 0L
                    || relightOracle.replayMatches() != relightOracle.replayAttempts()
                    || relightOracle.publishedCandidates() <= 0L
                    || relightOracle.mismatchedTasks() != 0L
                    || relightOracle.byteMismatches() != 0L
                    || relightOracle.staticShadowMismatches() != 0L
                    || relightOracle.scopeFailures() != 0L
                    || relightOracle.staleCandidates() != 0L
                    || relightOracle.discardedCandidates() != 0L
                    || relightOracle.errors() != 0L
                    || relightOracle.skippedFullRemeshes() != 0L
                    || relightCache.liveBytes() > relightCache.capacityBytes()
                    || relightCache.pinnedLeases() != 0L) {
                fail(minecraft, "TORCH_EPOCH exact relight oracle did not prove a zero-mismatch full-remesh comparison");
                return;
            }
        }
        if (relightFast.configured()) {
            if (!relightFast.active()
                    || relightFast.epochId() != this.torchEpochToken
                    || relightFast.taskDecisions() <= 0L
                    || relightFast.fastOutputsCreated() <= 0L
                    || relightFast.acceptedOutputs() <= 0L
                    || relightFast.compactCommits() <= 0L
                    || relightFast.createdGeometryBytes() <= 0L
                    || relightFast.taskDecisions()
                    != relightFast.fastOutputsCreated()
                    + relightFast.fallbackToOriginal()
                    + relightFast.cancelledTasks()
                    || relightFast.originalCalls() != relightFast.fallbackToOriginal()
                    || relightFast.fastOutputsCreated()
                    != relightFast.acceptedOutputs() + relightFast.staleOrDisposedOutputs()
                    || relightFast.acceptedOutputs()
                    != relightFast.compactCommits() + relightFast.fullUploadCommits()
                    || relightFast.fullUploadCommits() != 0L
                    || relightFast.forcedRebuilds() != 0L
                    || relightFast.generationMismatches() != 0L
                    || relightFast.topologyFallbacks() != 0L
                    || relightFast.replayFallbacks() != 0L
                    || relightFast.reconstructionFallbacks() != 0L
                    || relightFast.errors() != 0L
                    || targetSectionCompactLightPatched) {
                fail(minecraft, "TORCH_EPOCH relight fast path violated its exact lifecycle contract");
                return;
            }
        }
        if (snapshot.finalBuilderQueueDepth() != 0
                || snapshot.finalBusyWorkerCount() != 0
                || snapshot.finalPendingResultCount() != 0) {
            fail(minecraft, "TORCH_EPOCH Sodium builder work did not drain");
            return;
        }
        if (snapshot.rebuildRequestCount() == 0L
                || snapshot.rebuildTaskCount() == 0L
                || snapshot.buildOutputCount() == 0L
                || snapshot.acceptedMeshPayloadBytes() == 0L) {
            fail(minecraft, "TORCH_EPOCH did not observe the expected rebuild lifecycle");
            return;
        }
        if (sidecar.configured()) {
            if (!sidecar.runtimeActive()
                    || sidecar.fallbackCount() != 0L
                    || snapshot.sidecarFallbackCount() != 0L) {
                fail(minecraft, "TORCH_EPOCH Sodium light sidecar entered its legacy fallback path");
                return;
            }
            if (sidecar.patchedPipelineCount() == 0) {
                fail(minecraft, "TORCH_EPOCH did not observe a patched Sodium light pipeline");
                return;
            }

            long acceptedGeometryBytes = snapshot.acceptedGeometryPayloadBytes();
            if (acceptedGeometryBytes <= 0L
                    || acceptedGeometryBytes % SodiumLightSidecarPacking.GEOMETRY_VERTEX_STRIDE != 0L) {
                fail(minecraft, "TORCH_EPOCH accepted geometry payload was not compact Sodium vertex data");
                return;
            }
            long inPlaceGeometryBytes = snapshot.inPlaceGeometryRefreshBytes();
            long inPlaceOutputs = snapshot.inPlaceGeometryRefreshOutputs();
            long uniqueInPlaceSections = snapshot.uniqueInPlaceGeometryRefreshSections();
            long inPlaceMeshCommands = snapshot.inPlaceGeometryRefreshMeshCommands();
            long fullUploadGeometryBytes = acceptedGeometryBytes - snapshot.geometryBytesElided();
            if (!targetSectionProducedOutput) {
                fail(minecraft, "TORCH_EPOCH did not observe an output for the torch-containing section");
                return;
            }
            if (targetSectionRefreshedInPlace) {
                fail(minecraft, "TORCH_EPOCH reused the torch-containing section despite mesh layout change");
                return;
            }
            if (inPlaceOutputs <= 0L
                    || inPlaceOutputs >= snapshot.buildOutputCount()
                    || uniqueInPlaceSections <= 0L
                    || uniqueInPlaceSections > inPlaceOutputs
                    || inPlaceMeshCommands < inPlaceOutputs
                    || inPlaceGeometryBytes <= 0L
                    || inPlaceGeometryBytes % SodiumLightSidecarPacking.GEOMETRY_VERTEX_STRIDE != 0L
                    || fullUploadGeometryBytes <= 0L
                    || fullUploadGeometryBytes % SodiumLightSidecarPacking.GEOMETRY_VERTEX_STRIDE != 0L) {
                fail(minecraft, "TORCH_EPOCH did not split resident refreshes from full geometry uploads");
                return;
            }
            long expectedUploadedSidecarBytes = acceptedGeometryBytes
                    / SodiumLightSidecarPacking.GEOMETRY_VERTEX_STRIDE
                    * SodiumLightSidecarPacking.SIDECAR_VERTEX_STRIDE;
            if (snapshot.sidecarProducedBytes() != expectedUploadedSidecarBytes
                    || snapshot.sidecarUploadedBytes() != expectedUploadedSidecarBytes
                    || snapshot.sidecarUploadCommands() == 0L) {
                fail(minecraft, "TORCH_EPOCH Sodium light sidecar upload did not exactly mirror accepted geometry bytes");
                return;
            }

            long liveGeometryBytes = sidecar.liveGeometryBytes();
            if (sidecar.companionCount() == 0
                    || liveGeometryBytes <= 0L
                    || liveGeometryBytes % SodiumLightSidecarPacking.GEOMETRY_VERTEX_STRIDE != 0L
                    || sidecar.liveSidecarBytes() != liveGeometryBytes
                    / SodiumLightSidecarPacking.GEOMETRY_VERTEX_STRIDE
                    * SodiumLightSidecarPacking.SIDECAR_VERTEX_STRIDE) {
                fail(minecraft, "TORCH_EPOCH Sodium light sidecar live storage ratio changed from 10 percent");
                return;
            }
        }

        if (lightPatch.configured()) {
            if (!lightPatch.runtimeActive()
                    || lightPatch.fallbackCount() != 0L
                    || snapshot.compactLightPatchFallbackCount() != 0L) {
                fail(minecraft, "TORCH_EPOCH compact Sodium light patch entered a fallback path");
                return;
            }
            if (!targetSectionProducedOutput) {
                fail(minecraft, "TORCH_EPOCH compact light patch did not observe the torch-containing section");
                return;
            }
            if (targetSectionCompactLightPatched) {
                fail(minecraft, "TORCH_EPOCH compact light patch reused the geometry-changing target section");
                return;
            }

            long acceptedGeometryBytes = snapshot.acceptedGeometryPayloadBytes();
            long inPlaceOutputs = snapshot.inPlaceGeometryRefreshOutputs();
            long uniqueInPlaceSections = snapshot.uniqueInPlaceGeometryRefreshSections();
            long inPlaceGeometryBytes = snapshot.inPlaceGeometryRefreshBytes();
            long inPlaceMeshCommands = snapshot.inPlaceGeometryRefreshMeshCommands();
            long compactOutputs = snapshot.compactLightPatchOutputs();
            long uniqueCompactSections = snapshot.uniqueCompactLightPatchSections();
            long geometryBytesElided = snapshot.geometryBytesElided();
            long geometryMeshCommandsElided = snapshot.geometryMeshCommandsElided();
            long nativeDispatches = snapshot.nativeLightPatchDispatches();
            long nativeMeshCommands = snapshot.nativeLightPatchMeshCommands();
            long fullSubmittedGeometryBytes = acceptedGeometryBytes - geometryBytesElided;
            if (compactOutputs <= 0L
                    || compactOutputs > inPlaceOutputs
                    || uniqueCompactSections <= 0L
                    || uniqueCompactSections > compactOutputs
                    || uniqueCompactSections > uniqueInPlaceSections
                    || geometryBytesElided <= 0L
                    || geometryBytesElided > inPlaceGeometryBytes
                    || geometryBytesElided % SodiumLightSidecarPacking.GEOMETRY_VERTEX_STRIDE != 0L
                    || geometryMeshCommandsElided < compactOutputs
                    || geometryMeshCommandsElided > inPlaceMeshCommands
                    || nativeDispatches <= 0L
                    || nativeDispatches > nativeMeshCommands
                    || nativeMeshCommands != geometryMeshCommandsElided
                    || fullSubmittedGeometryBytes <= 0L
                    || fullSubmittedGeometryBytes
                    % SodiumLightSidecarPacking.GEOMETRY_VERTEX_STRIDE != 0L) {
                fail(minecraft, "TORCH_EPOCH compact light-patch accounting was not an exact in-place subset");
                return;
            }

            long expectedUploadedSidecarBytes = acceptedGeometryBytes
                    / SodiumLightSidecarPacking.GEOMETRY_VERTEX_STRIDE
                    * SodiumLightSidecarPacking.SIDECAR_VERTEX_STRIDE;
            if (acceptedGeometryBytes <= 0L
                    || acceptedGeometryBytes
                    % SodiumLightSidecarPacking.GEOMETRY_VERTEX_STRIDE != 0L
                    || snapshot.sidecarProducedBytes() != expectedUploadedSidecarBytes
                    || snapshot.sidecarUploadedBytes() != expectedUploadedSidecarBytes) {
                fail(minecraft, "TORCH_EPOCH compact light patch did not preserve exact sidecar coverage");
                return;
            }
        }

        this.torchEpochFinished = true;
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=TORCH_EPOCH_END route={} position={},{},{} measured_frame={} rebuild_requests={} unique_requested_sections={} meshing_tasks={} unique_meshed_sections={} mesh_outputs={} unique_uploaded_sections={} accepted_mesh_payload_bytes={} in_place_outputs={} unique_in_place_sections={} in_place_geometry_bytes={} full_upload_geometry_bytes={} target_section_output={} target_section_in_place={} max_builder_queue_depth={} final_builder_queue_depth={} max_busy_workers={} final_busy_workers={} max_pending_results={} final_pending_results={} max_pending_age_ns={} telemetry_errors={} telemetry_overflow={}",
                this.route.routeId(),
                config.x(),
                config.y(),
                config.z(),
                this.measuredFrames,
                snapshot.rebuildRequestCount(),
                snapshot.uniqueRebuildRequestSections(),
                snapshot.rebuildTaskCount(),
                snapshot.uniqueRebuildTaskSections(),
                snapshot.buildOutputCount(),
                snapshot.uniqueBuildOutputSections(),
                snapshot.acceptedMeshPayloadBytes(),
                snapshot.inPlaceGeometryRefreshOutputs(),
                snapshot.uniqueInPlaceGeometryRefreshSections(),
                snapshot.inPlaceGeometryRefreshBytes(),
                submittedGeometryBytes,
                targetSectionProducedOutput,
                targetSectionRefreshedInPlace,
                snapshot.maximumBuilderQueueDepth(),
                snapshot.finalBuilderQueueDepth(),
                snapshot.maximumBusyWorkerCount(),
                snapshot.finalBusyWorkerCount(),
                snapshot.maximumPendingResultCount(),
                snapshot.finalPendingResultCount(),
                snapshot.maximumPendingAgeNanos(),
                snapshot.errorCount(),
                snapshot.overflowCount()
        );
    }

    private void waitForRoute(final Minecraft minecraft) {
        if (this.route == null) {
            fail(minecraft, "deterministic route configuration is unavailable");
            return;
        }
        if (GiTransportRuntime.isPopulationRequested() && GiTransportRuntime.isInvalid()) {
            fail(minecraft, "G4 transport admission failed: "
                    + GiTransportRuntime.invalidReason());
            return;
        }
        if (GiLiveRuntime.isRequested()
                && GiLiveRuntime.admissionState() == GiLiveRuntime.AdmissionState.INVALID) {
            fail(minecraft, "G6 live GI admission failed: " + GiLiveRuntime.invalidReason());
            return;
        }
        if (GiReceiverRuntime.isRequested()
                && (GiReceiverRuntime.admission().state()
                == GiReceiverRuntime.AdmissionState.INVALID
                || GiReceiverRuntime.admission().carrierSkipCount() != 0L)) {
            fail(minecraft, "G5 receiver admission failed: "
                    + (GiReceiverRuntime.admission().carrierSkipCount() != 0L
                    ? GiReceiverRuntime.admission().lastCarrierSkipReason()
                    : GiReceiverRuntime.admission().invalidReason()));
            return;
        }
        restoreBenchmarkWindowFocus(minecraft);
        boolean preparingDenseCave = !this.routeApplyRequested
                && this.route.routeId().startsWith(DENSE_CAVE_STAGE0_ROUTE_PREFIX);
        if (preparingDenseCave) {
            boolean loading = minecraft.gui.screen() instanceof net.minecraft.client.gui.screens.LevelLoadingScreen;
            boolean terrainReady = !loading && minecraft.levelRenderer.hasRenderedAllSections();
            if (!denseCaveInitialTerrainReady(loading, terrainReady)) {
                // Changing blocks during the initial Sodium builds can strand older voxel section revisions.
                long now = System.nanoTime();
                if (this.denseCaveTerrainWaitStartedNanos == 0L) {
                    this.denseCaveTerrainWaitStartedNanos = now;
                } else if (now - this.denseCaveTerrainWaitStartedNanos >= DENSE_CAVE_TERRAIN_TIMEOUT_NANOS) {
                    fail(minecraft, "initial client terrain was not ready before dense cave preparation");
                }
                return;
            }
            if (this.denseCaveTerrainWaitStartedNanos != 0L) {
                this.denseCaveTerrainWaitStartedNanos = 0L;
                this.stageFrames = 1;
            }
        }
        String identityMismatch = clientIdentityMismatch(minecraft);
        if (identityMismatch != null) {
            fail(minecraft, identityMismatch);
            return;
        }
        if (!this.routeClientStateApplied) {
            minecraft.options.setCameraType(CameraType.FIRST_PERSON);
            minecraft.setCameraEntity(minecraft.player);
            this.routeClientStateApplied = true;
        }
        if (!this.routeApplyRequested) {
            if (preparingDenseCave) {
                Metallum.LOGGER.info("METALLUM_BENCHMARK EVENT=DENSE_CAVE_CLIENT_READY route={}",
                        this.route.routeId());
            }
            long token = submitRouteServerCheck(minecraft, true);
            if (token != 0L) {
                this.routeApplyToken = token;
                this.routeApplyRequested = true;
            }
        }
        if (this.routeApplyRequested
                && !this.routeApplyLogged
                && this.completedRouteServerToken >= this.routeApplyToken) {
            this.routeApplyLogged = true;
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=ROUTE_APPLY route={} fixture={} player={}/{} dimension={}",
                    this.route.routeId(),
                    this.route.fixtureId(),
                    this.route.playerName(),
                    this.route.playerUuid(),
                    this.route.dimensionName()
            );
        }
        if (shouldEmitServerTicksFrozenEvidence(
                this.routeApplyLogged,
                this.routeServerTicksFrozenLogged,
                this.routeServerTicksFrozen
        )) {
            this.routeServerTicksFrozenLogged = true;
            Metallum.LOGGER.info("METALLUM_BENCHMARK EVENT=SERVER_TICKS_FROZEN");
        }

        if (this.routeApplyLogged && this.routeServerCheckCountdown-- <= 0) {
            if (!this.routeServerTaskPending.get()) {
                submitRouteServerCheck(minecraft, false);
                this.routeServerCheckCountdown = ROUTE_SERVER_CHECK_INTERVAL_FRAMES;
            }
        }

        if (this.routeApplyLogged) {
            String l6SetupFailure = ensureL6DynamicShadowReady(minecraft);
            if (l6SetupFailure != null) {
                fail(minecraft, l6SetupFailure);
                return;
            }
            String g6MatrixSetupFailure = ensureG6MatrixReady(minecraft);
            if (g6MatrixSetupFailure != null) {
                fail(minecraft, g6MatrixSetupFailure);
                return;
            }
        }

        String clientMismatch = clientRouteMismatch(minecraft, true);
        if (this.stageFrames % 100 == 0) {
            Metallum.LOGGER.info("METALLUM_BENCHMARK_DEBUG waiting_for_route mismatch client={} server={} stable_frames={} target_stable_frames={}",
                    clientMismatch, this.routeServerMismatch, this.routeStableFrames, this.route.stableFrames());
        }
        if (this.routeApplyLogged
                && this.routeServerTicksFrozenLogged
                && this.routeServerMismatch == null
                && clientMismatch == null) {
            this.routeStableFrames++;
        } else {
            this.routeStableFrames = 0;
        }
        boolean rawG4SourceReady = GiTransportRuntime.isBenchmarkSourceReady();
        if (GiTransportRuntime.isPopulationRequested()) {
            if (!rawG4SourceReady) {
                this.g4SourceReceiptFrames = 0;
            } else if (this.g4SourceReceiptFrames < G4_SOURCE_RECEIPT_FRAMES) {
                this.g4SourceReceiptFrames++;
                if (this.g4SourceReceiptFrames == G4_SOURCE_RECEIPT_FRAMES) {
                    Metallum.LOGGER.info(
                            "METALLUM_BENCHMARK EVENT=GI_G3_STARTUP_RECEIPT "
                                    + "active_frames=24 drain_frames={} status=PASS",
                            G4_SOURCE_RECEIPT_FRAMES
                    );
                }
            }
        }
        boolean g4SourceReady = !GiTransportRuntime.isPopulationRequested()
                || this.g4SourceReceiptFrames >= G4_SOURCE_RECEIPT_FRAMES;
        if (GiTransportRuntime.isPopulationRequested()
                && !this.g4ModePreapplied
                && this.routeStableFrames >= this.route.stableFrames()
                && !GiSemanticController.global().hasActiveCandidates()
                && !this.routeServerTaskPending.get()) {
            this.sequence.getFirst().apply();
            this.g4ModePreapplied = true;
            this.routeStableFrames = 0;
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=GI_G4_MODE_FROZEN "
                            + "mode=OFF phase=PRE_ROUTE status=PASS"
            );
            return;
        }
        if (GiTransportRuntime.isPopulationRequested()
                && this.g4ModePreapplied
                && !GiTransportRuntime.hasSourcePreparationStarted()
                && this.routeStableFrames >= this.route.stableFrames()
                && !GiSemanticController.global().hasActiveCandidates()
                && !this.routeServerTaskPending.get()) {
            GiTransportRuntime.beginSourcePreparation();
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=GI_G3_PREPARE_BEGIN "
                            + "route={} stable_frames={} candidates=0 status=PASS",
                    this.route.routeId(),
                    this.routeStableFrames
            );
        }
        if (this.routeStableFrames >= this.route.stableFrames()
                && g4SourceReady
                && !this.routeServerTaskPending.get()) {
            String lightingAdmissionFailure = verifyLightingAdmission(minecraft);
            if (lightingAdmissionFailure != null) {
                fail(minecraft, lightingAdmissionFailure);
                return;
            }
            if (isPregeneratedNether()) {
                Metallum.LOGGER.info(
                        "METALLUM_NETHER_READY route={} client_full={} tracked={} loaded={} radius={} stable_frames={}",
                        this.route.routeId(), this.netherLoadedColumns, this.netherExpectedColumns,
                        minecraft.level.getChunkSource().getLoadedChunksCount(), this.expectedRenderDistance,
                        this.routeStableFrames);
            }
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=ROUTE_READY route={} stable_frames={} pose=[{},{},{};{},{}] max_fps={} resolved_gui_scale={} resource_packs={}",
                    this.route.routeId(),
                    this.route.stableFrames(),
                    this.route.x(),
                    this.route.y(),
                    this.route.z(),
                    this.route.yaw(),
                    this.route.pitch(),
                    this.expectedMaxFps,
                    minecraft.getWindow().getGuiScale(),
                    String.join(",", this.expectedResourcePackIds)
            );
            this.stage = Stage.RUNNING;
            this.segmentIndex = 0;
            startSegment();
            return;
        }
        if (this.stageFrames >= this.route.timeoutFrames()) {
            String reason = clientMismatch != null ? clientMismatch : this.routeServerMismatch;
            if (reason == null && !g4SourceReady) {
                reason = "G4 frozen G3 source did not settle before route timeout";
            }
            fail(
                    minecraft,
                    "deterministic route did not stabilize before timeout"
                            + (reason == null ? "" : ": " + reason)
            );
        }
    }

    static boolean denseCaveInitialTerrainReady(final boolean loading, final boolean terrainReady) {
        return !loading && terrainReady;
    }

    /**
     * Makes the renderer's fail-closed behavior explicit to the benchmark.
     * Interactive fallback is safe; using it as a cheaper timing workload is not.
     */
    private String verifyLightingAdmission(final Minecraft minecraft) {
        this.advancedTelemetryRequalificationPending = false;
        AdvancedLightingRuntime.BenchmarkStatus runtime = AdvancedLightingRuntime.benchmarkStatus();
        BenchmarkLightingAdmission.Decision decision = BenchmarkLightingAdmission.evaluate(
                this.expectedLightingModel,
                RendererConfig.lastLoadStatus(),
                runtime
        );
        boolean passed = decision.valid();
        if (this.g6ReloadAwaitingGeneration >= 0L) {
            if (!passed || decision.generationId() <= this.g6ReloadAwaitingGeneration) {
                return "G6 resource reload did not present a fresh Advanced generation after the loading overlay";
            }
            Metallum.LOGGER.info("METALLUM_BENCHMARK EVENT=GI_G6_RELOAD_ADVANCED status=PASS generation={}",
                    decision.generationId());
            this.g6ReloadAwaitingGeneration = -1L;
        }
        // During the functional matrix's own pack reload the loading overlay
        // can be presented between shader preflight and generation activation.
        // Require a new, fully healthy generation on the very next presentation.
        if (!passed && this.g6MatrixResourceReload != null && this.advancedAdmissionLogged
                && this.segmentPhase == SegmentPhase.MEASURE && this.route.g6Matrix() != null
                && !this.g6MatrixResourceReload.isCompletedExceptionally()
                && isG6ReloadHandoff(decision, minecraft.gui.overlay() instanceof LoadingOverlay,
                        runtime.benchmarkBlocker().isEmpty())) {
            this.g6ReloadAwaitingGeneration = decision.generationId();
            Metallum.LOGGER.info("METALLUM_BENCHMARK EVENT=GI_G6_RELOAD_ADVANCED status=WAIT "
                            + "loading_overlay=true previous_generation={} shader_epoch={}",
                    decision.generationId(), decision.shaderAdmissionEpoch());
            return null;
        }
        long nowNanos = System.nanoTime();
        if (passed) {
            boolean requalified = this.advancedTelemetryRequalificationStartedNanos != 0L;
            if (!this.advancedAdmissionLogged || requalified) {
                Metallum.LOGGER.info(
                        "METALLUM_BENCHMARK EVENT=ADVANCED_ADMISSION expected={} schema={} defaults_used={} requested={} resolved={} l3={} l5={} l6={} status=PASS generation={} shader_epoch={} reason=none",
                        decision.required().name().toLowerCase(),
                        decision.parsedSchema(),
                        decision.defaultsUsed(),
                        decision.requested(),
                        decision.resolved(),
                        decision.l3Active(),
                        decision.l5Active(),
                        decision.l6Active(),
                        decision.generationId(),
                        decision.shaderAdmissionEpoch()
                );
            }
            if (requalified) {
                this.advancedTelemetryRequalificationCompleted = true;
                Metallum.LOGGER.info(
                        "METALLUM_BENCHMARK EVENT=ADVANCED_REQUALIFICATION status=PASS "
                                + "frames_waited={} elapsed_ms={} generation={} shader_epoch={}",
                        this.advancedTelemetryRequalificationSourceFrames,
                        (nowNanos - this.advancedTelemetryRequalificationStartedNanos) / 1_000_000L,
                        decision.generationId(),
                        decision.shaderAdmissionEpoch()
                );
                this.advancedTelemetryRequalificationStartedNanos = 0L;
                this.advancedTelemetryRequalificationSourceFrames = 0;
                this.advancedTelemetryRequalificationWaitLogged = false;
            }
            this.advancedAdmissionLogged = true;
            return null;
        }

        if (BenchmarkLightingAdmission.isAdvancedFrameHealthRequalificationPending(
                decision,
                this.advancedAdmissionLogged
        )) {
            if (this.advancedTelemetryRequalificationStartedNanos == 0L) {
                if (++this.advancedTelemetryRequalificationCycles > 3) {
                    return "Advanced frame-health telemetry exceeded three requalification gaps";
                }
                this.advancedTelemetryRequalificationStartedNanos = nowNanos;
                this.advancedTelemetryRequalificationSourceFrames = 0;
            }
            if (!this.advancedTelemetryRequalificationWaitLogged) {
                Metallum.LOGGER.warn(
                        "METALLUM_BENCHMARK EVENT=ADVANCED_REQUALIFICATION status=WAIT "
                                + "expected_generation=new frame_health=missing bound_frames=120 bound_ms=2000"
                );
                this.advancedTelemetryRequalificationWaitLogged = true;
            }
            if (nowNanos - this.advancedTelemetryRequalificationStartedNanos >= 2_000_000_000L
                    || this.advancedTelemetryRequalificationSourceFrames >= 120) {
                return "Advanced telemetry did not requalify within the bounded warmup window";
            }
            this.advancedTelemetryRequalificationPending = true;
            return null;
        }

        Metallum.LOGGER.error(
                "METALLUM_BENCHMARK EVENT=ADVANCED_ADMISSION expected={} schema={} defaults_used={} requested={} resolved={} l3={} l5={} l6={} status=FAIL generation={} shader_epoch={} reason={}",
                decision.required().name().toLowerCase(),
                decision.parsedSchema(),
                decision.defaultsUsed(),
                decision.requested(),
                decision.resolved(),
                decision.l3Active(),
                decision.l5Active(),
                decision.l6Active(),
                decision.generationId(),
                decision.shaderAdmissionEpoch(),
                decision.reason()
        );
        return "benchmark lighting admission failed: " + decision.reason();
    }

    static boolean isG6ReloadHandoff(
            BenchmarkLightingAdmission.Decision decision, boolean loadingOverlay, boolean noFrameFailure
    ) {
        return loadingOverlay && noFrameFailure && decision.admitted() && !decision.defaultsUsed()
                && decision.required() == BenchmarkLightingAdmission.RequiredModel.ADVANCED
                && "advanced".equals(decision.requested()) && "vanilla".equals(decision.resolved())
                && decision.generationId() >= 0L && decision.l3Active() && decision.l5Active() && decision.l6Active();
    }

    private void beginBoundaryCheck(
            final Minecraft minecraft,
            final RouteCheckEvent event
    ) {
        // The hook runs AFTER Surface.present and encoder submission. The Nth admitted
        // source already captured MEASURE at registration; later submissions must not.
        if (event == RouteCheckEvent.MEASURE_END) {
            if (!shouldCloseBenchmarkTiming(true, this.measuredFrames, this.measureFrames)) {
                fail(minecraft, "measurement boundary has an incorrect admitted source census");
                return;
            }
            if (this.measurementTimingBoundary.closeAtMeasurementEnd()
                    && MetalGpuTiming.isReportEnabled()) {
                MetalGpuTiming.completeBenchmark(
                        this.segmentIndex, this.sequence.get(this.segmentIndex).name()
                );
                Metallum.LOGGER.info(
                        "METALLUM_BENCHMARK EVENT=GPU_TIMING_MEASURE_CLOSE index={} "
                                + "measured_frame={} reason=validated_measure_end",
                        this.segmentIndex + 1, this.measuredFrames
                );
            }
        }
        restoreL6DynamicShadowMotion(minecraft);
        this.boundaryCheckEvent = event;
        this.boundaryCheckFrames = 0;
        this.boundaryCheckToken = submitRouteServerCheck(minecraft, false);
        this.segmentPhase = event == RouteCheckEvent.MEASURE_START
                ? SegmentPhase.WAIT_MEASURE_START_CHECK
                : SegmentPhase.WAIT_REPORTS;
        if (event == RouteCheckEvent.MEASURE_END && this.fiValidationRequired
                && !MetalGpuTiming.isReportEnabled()) {
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=REPORTS_NOT_REQUESTED scope=FI_FUNCTIONAL_TIMING_DISABLED");
            this.segmentPhase = SegmentPhase.WAIT_MEASURE_END_CHECK;
        } else if (event == RouteCheckEvent.MEASURE_END) {
            this.reportWaitFrames = 0;
            this.reportWaitStartedNanos = System.nanoTime();
        }
    }

    private void pollBenchmarkReports(final Minecraft minecraft) {
        this.reportWaitFrames++;
        final int status;
        try {
            status = MetalGpuTiming.closedMeasurementStatus(this.segmentIndex, this.measureFrames);
        } catch (RuntimeException | LinkageError unavailable) {
            fail(minecraft, "closed measurement report census is unavailable");
            return;
        }
        BenchmarkReportWait.Decision decision = BenchmarkReportWait.evaluate(status,
                System.nanoTime() - this.reportWaitStartedNanos,
                this.reportWaitFrames, this.route.timeoutFrames());
        switch (decision) {
            case READY -> {
                Metallum.LOGGER.info("METALLUM_BENCHMARK EVENT=REPORTS_READY index={} admitted={} windows={} partial=0 pending=0 status=PASS",
                        this.segmentIndex + 1, this.measureFrames, this.measureFrames / 300);
                this.segmentPhase = SegmentPhase.WAIT_MEASURE_END_CHECK;
                pollBoundaryCheck(minecraft);
            }
            case FAILED -> fail(minecraft, "closed measurement report census rejected: status=" + status);
            case TIMED_OUT -> fail(minecraft, "closed measurement reports did not drain before timeout");
            case PENDING -> { }
        }
    }

    private void pollBoundaryCheck(final Minecraft minecraft) {
        this.boundaryCheckFrames++;
        if (this.boundaryCheckEvent == RouteCheckEvent.MEASURE_END
                && GiVisualImageProbe.enabled() && !this.visualImageProbeArtifactsValidated) {
            if (this.visualImageProbe == null || this.visualImageProbe.failure() != null) {
                fail(minecraft, "GI raw image probe did not complete cleanly before route exit: "
                        + (this.visualImageProbe == null ? "not allocated" : this.visualImageProbe.failure()));
                return;
            }
            if (this.visualImageProbe.pending()) {
                if (this.boundaryCheckFrames >= this.route.timeoutFrames()) {
                    fail(minecraft, "timed out waiting for the final asynchronous GI raw image capture");
                }
                return;
            }
            String videoFailure = validateVisualProbeVideoArtifacts();
            if (videoFailure != null) {
                fail(minecraft, videoFailure);
                return;
            }
            if (this.visualImageProbeCaptureCount != this.visualImageProbeLabels.length) {
                fail(minecraft, "GI raw image probe produced " + this.visualImageProbeCaptureCount
                        + " of " + this.visualImageProbeLabels.length + " scheduled captures");
                return;
            }
            for (String label : this.visualImageProbeLabels) {
                if (label == null
                        || !Files.isRegularFile(this.visualImageProbeDirectory.resolve(label + ".rgba16f.bin"))
                        || !Files.isRegularFile(this.visualImageProbeDirectory.resolve(label + ".linear-rgba32f.bin"))
                        || !Files.isRegularFile(this.visualImageProbeDirectory.resolve(label + ".image.json"))) {
                    fail(minecraft, "GI raw image probe artifact set is incomplete for " + label);
                    return;
                }
            }
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=GI_VISUAL_PROBE_GPU_IMAGE status=COMPLETE captures={} directory={} component={}",
                    this.visualImageProbeCaptureCount, this.visualImageProbeDirectory,
                    GiLiveReceiverShaderPatcher.visualProbeComponent() == null ? "none"
                            : GiLiveReceiverShaderPatcher.visualProbeComponent()
            );
            if (this.visualProbeVideoEnabled) {
                Metallum.LOGGER.info(
                        "METALLUM_BENCHMARK EVENT=GI_VISUAL_PROBE_VIDEO_COMPLETE route={} captured={} skipped_pending={} skipped_fixed_capture={} scheduled={} start_frame={} end_frame={} step_frames={} min_captured={} frames={} status=PASS",
                        this.route.routeId(), this.visualProbeVideoCaptureCount,
                        this.visualProbeVideoSkippedPending,
                        this.visualProbeVideoSkippedFixedCapture,
                        VISUAL_PROBE_VIDEO_MAX_SCHEDULED_FRAMES,
                        VISUAL_PROBE_VIDEO_START_FRAME,
                        VISUAL_PROBE_VIDEO_END_FRAME - 1,
                        VISUAL_PROBE_VIDEO_STEP_FRAMES,
                        VISUAL_PROBE_VIDEO_MIN_CAPTURED_FRAMES,
                        visualProbeVideoFramesSummary()
                );
            }
            this.visualImageProbe.close();
            this.visualImageProbe = null;
            this.visualImageProbeArtifactsValidated = true;
        }
        if (this.boundaryCheckToken == 0L && !this.routeServerTaskPending.get()) {
            this.boundaryCheckToken = submitRouteServerCheck(minecraft, false);
        }
        if (this.routeServerFailure != null) {
            fail(minecraft, this.routeServerFailure);
            return;
        }
        if (this.boundaryCheckToken == 0L
                || this.completedRouteServerToken < this.boundaryCheckToken
                || this.routeServerTaskPending.get()) {
            if (this.boundaryCheckFrames >= this.route.timeoutFrames()) {
                fail(minecraft, "timed out waiting for the route boundary check");
            }
            return;
        }
        if (this.routeServerMismatch != null) {
            fail(minecraft, "server route boundary mismatch: " + this.routeServerMismatch);
            return;
        }
        String clientMismatch = clientRouteMismatch(minecraft, false);
        if (clientMismatch != null) {
            fail(minecraft, "client route boundary mismatch: " + clientMismatch);
            return;
        }

        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=ROUTE_CHECK event={} route={} status=ready",
                this.boundaryCheckEvent,
                this.route.routeId()
        );
        if (this.boundaryCheckEvent == RouteCheckEvent.MEASURE_START) {
            String g6WarmupFailure = verifyGiLiveWarmupAdmission();
            if (g6WarmupFailure != null) {
                fail(minecraft, g6WarmupFailure);
                return;
            }
            String reflectionAdmissionFailure = verifyVertexReflectionAdmission();
            if (reflectionAdmissionFailure != null) {
                fail(minecraft, reflectionAdmissionFailure);
                return;
            }
            if (this.fiValidationRequired && !this.fiMeasurement.started()) {
                String failure = this.fiMeasurement.begin();
                if (failure != null) {
                    fail(minecraft, failure);
                    return;
                }
            }
            GiTransportRuntime.beginBenchmarkMeasurement();
            GiLiveRuntime.beginBenchmarkMeasurement();
            this.measurementTimingBoundary.begin();
            if (this.route.g6Matrix() != null) {
                this.g6MatrixMeasurementAccountedBytes =
                        GiLiveRuntime.finalSnapshot().accountedBytes();
            }
            MetalGpuTiming.beginBenchmarkMeasurement(
                    this.segmentIndex,
                    this.sequence.get(this.segmentIndex).name()
            );
            if (this.route.l6DynamicShadow() != null) {
                L6DynamicShadowBenchmarkTelemetry.begin(this.measureFrames);
            }
            com.metallum.client.lighting.AdvancedLightRegistry.global().resetBenchmarkTelemetry();
            if (this.captureScreenshots
                    && !this.fiValidationRequired
                    && !GiLiveRuntime.isRequested()
                    && this.route.torchEpoch() == null) {
                Screenshot.grab(minecraft, false);
                Metallum.LOGGER.info(
                        "METALLUM_BENCHMARK EVENT=SCREENSHOT_REQUESTED index={} mode={}",
                        this.segmentIndex + 1,
                        this.sequence.get(this.segmentIndex)
                );
            }
            this.measuredFrames = 0;
            java.util.Arrays.fill(this.measurementSourceDispositions, 0L);
            java.util.Arrays.fill(this.measurementSourcePreparationStatuses, 0L);
            this.consecutiveRejectedSourceFrames = 0;
            this.segmentPhase = SegmentPhase.MEASURE;
            if (!this.sourceCapSequence.isEmpty()) {
                this.sourceCapSequenceIndex = 0;
                if (!beginSpatialSourceCapPhase(minecraft)) {
                    return;
                }
            }
            TerrainBatchVolume.begin();
            logSegmentEvent("MEASURE_START");
            if (this.nightStability != null) {
                if (this.route.visualProbe() != null || this.route.g6Matrix() != null
                        || (this.route.l6DynamicShadow() != null
                        && !this.nightStability.isLightProfile()
                        && !this.nightStability.isStaticProfile())
                        || this.sequence.size() != 1) {
                    fail(minecraft, "Live stability diagnostic requires one STATIC, TORCH_TOGGLE, or light L6 route");
                    return;
                }
                this.nightStability.start(minecraft, this.route.x(), this.route.y(), this.route.z(), this.route.yaw(), this.route.pitch(), this.route.l6DynamicShadow() != null);
            }
            return;
        }

        if (this.nightStability != null && this.nightStability.finalFailure() != null) {
            fail(minecraft, this.nightStability.finalFailure());
            return;
        }
        this.segmentIndex++;
        if (this.segmentIndex >= this.sequence.size()) {
            String g6FinalFailure = null;
            String g5FinalFailure = null;
            boolean completeLogged = false;
            if (GiLiveRuntime.isRequested()) {
                GiLiveRuntime.FinalSnapshot snapshot = GiLiveRuntime.finalSnapshot();
                long currentDeviceGeneration = GiLiveRuntime.deviceGeneration();
                boolean staticQualityRoute = giQualityStaticRoute();
                boolean blockSlaValid = staticQualityRoute && snapshot.blockSamples() == 0L
                        ? snapshot.blockP95Submits() == -1 && snapshot.blockP99Submits() == -1
                        && !snapshot.blockSla()
                        : snapshot.blockSamples() > 0L && snapshot.blockP95Submits() <= 8
                        && snapshot.blockP99Submits() <= 16 && snapshot.blockSla();
                boolean g7Stable = true;
                if (staticQualityRoute) {
                    long zeroBefore = snapshot.measurementStartTerrainZeroBindings();
                    long zeroNow = snapshot.terrainZeroBindings();
                    long fieldBefore = snapshot.measurementStartTerrainFieldBindings();
                    long fieldNow = snapshot.terrainFieldBindings();
                    boolean stableStaticReceipt = visualProbeCurrentAllCascadeReceipt(
                            snapshot, currentDeviceGeneration
                    ) && zeroBefore >= 0L && zeroNow == zeroBefore
                            && fieldBefore >= 0L && fieldNow > fieldBefore;
                    g7Stable = stableStaticReceipt;
                    if (!stableStaticReceipt) {
                        g6FinalFailure = "G7 static route failed stable full-field/zero-binding receipt: zero="
                                + zeroBefore + "->" + zeroNow + " field=" + fieldBefore + "->" + fieldNow;
                    } else {
                        Metallum.LOGGER.info(
                                "METALLUM_BENCHMARK EVENT=GI_G7_STABLE route={} zero_before={} zero_now={} zero_delta=0 field_before={} field_now={} field_delta={} status=PASS contract=7",
                                this.route.routeId(), zeroBefore, zeroNow, fieldBefore, fieldNow,
                                fieldNow - fieldBefore
                        );
                    }
                }
                if (this.route.g6Matrix() != null) {
                    if (!this.g6MatrixFinalValidated) {
                        g6FinalFailure = "G6 matrix final receipt was not validated";
                    } else {
                        Metallum.LOGGER.info(
                                "METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_FINAL route={} "
                                        + "receipts=511 orbit_field_stable=true "
                                        + "queue_converged=true accounted_delta=0 "
                                        + "status=PASS contract=6",
                                this.route.routeId()
                        );
                    }
                }
                if (GiLiveRuntime.admissionState() != GiLiveRuntime.AdmissionState.READY
                        || !GiLiveRuntime.finalReceiptIsCurrent(
                        snapshot, currentDeviceGeneration
                )
                        || snapshot.readyMask() != 7
                        || snapshot.buildInFlight()
                        || snapshot.staleRejects() != 0L
                        || snapshot.rejectedCount() != 0L
                        || snapshot.accountedBytes() > GiLiveCoordinator.RESIDENT_BUDGET_BYTES
                        || snapshot.fieldGeneration() <= 0L
                        || snapshot.sourceTick() < 0L
                        || !g7Stable
                        || !blockSlaValid
                        || snapshot.schedulerPending() != 0
                        || snapshot.schedulerInFlight() != 0
                        || !snapshot.schedulerAlgebraExact()
                        || snapshot.schedulerQueued()
                        != snapshot.schedulerCompleted() + snapshot.schedulerDiscarded()
                        || snapshot.measurementStartAccountedBytes() <= 0L
                        || snapshot.measurementStartAccountedBytes()
                        != snapshot.accountedBytes()) {
                    g6FinalFailure = (g6FinalFailure == null ? "" : g6FinalFailure + "; ")
                            + (GiLiveRuntime.admissionState()
                            == GiLiveRuntime.AdmissionState.INVALID
                            ? GiLiveRuntime.invalidReason() + "; "
                            + giG6CensusSummary(snapshot, currentDeviceGeneration)
                            : "stable G6 ready/SLA/memory/current-receipt census was not clean; "
                            + giG6CensusSummary(snapshot, currentDeviceGeneration));
                } else {
                    Metallum.LOGGER.info(
                            "METALLUM_BENCHMARK EVENT=GI_G6_FINAL "
                                    + "state=READY device_generation={} "
                                    + "admission_emitted=true admission_device_generation={} "
                                    + "ready_mask={} build_in_flight=false "
                                    + "field_generation={} source_tick={} stale=0 rejected=0 "
                                    + "latest_terrain_device_generation={} "
                                    + "latest_terrain_submit={} latest_bind_status={} "
                                    + "latest_carrier_safe={} latest_frame_compatible={} "
                                    + "latest_ready_mask={} latest_exact_mask_nonzero={} "
                                    + "latest_field_generation={} latest_source_tick={} "
                                    + "combined_accounted_bytes={} cap_bytes={} "
                                    + "block_samples={} block_p95_submits={} "
                                    + "block_p99_submits={} block_sla={} "
                                    + "static_samples={} static_p95_submits={} "
                                    + "static_p99_submits={} static_sla={} "
                                    + "scroll_samples={} scroll_p95_submits={} "
                                    + "scroll_p99_submits={} scroll_sla={} "
                                    + "reset_samples={} reset_p95_submits={} "
                                    + "reset_p99_submits={} reset_sla={} "
                                    + "queue_queued={} queue_completed={} queue_discarded={} "
                                    + "queue_pending=0 queue_in_flight=0 queue_algebra=true "
                                    + "measurement_start_bytes={} accounted_delta=0 "
                                    + "readback_bytes=0 "
                                    + "status=PASS contract=6",
                            currentDeviceGeneration,
                            snapshot.admissionDeviceGeneration(),
                            snapshot.readyMask(),
                            snapshot.fieldGeneration(),
                            snapshot.sourceTick(),
                            snapshot.latestTerrainDeviceGeneration(),
                            snapshot.latestTerrainSubmitIndex(),
                            snapshot.latestTerrainBindStatus(),
                            snapshot.latestTerrainCarrierSafe(),
                            snapshot.latestTerrainFrameCompatible(),
                            snapshot.latestTerrainReadyMask(),
                            snapshot.latestTerrainExactMaskNonzero(),
                            snapshot.latestTerrainFieldGeneration(),
                            snapshot.latestTerrainSourceTick(),
                            snapshot.accountedBytes(),
                            GiLiveCoordinator.RESIDENT_BUDGET_BYTES,
                            snapshot.blockSamples(),
                            snapshot.blockP95Submits(),
                            snapshot.blockP99Submits(),
                            snapshot.blockSla(),
                            snapshot.staticSourceSamples(),
                            snapshot.staticSourceP95Submits(),
                            snapshot.staticSourceP99Submits(),
                            snapshot.staticSourceSla(),
                            snapshot.scrollSamples(),
                            snapshot.scrollP95Submits(),
                            snapshot.scrollP99Submits(),
                            snapshot.scrollSla(),
                            snapshot.fullResetSamples(),
                            snapshot.fullResetP95Submits(),
                            snapshot.fullResetP99Submits(),
                            snapshot.fullResetSla(),
                            snapshot.schedulerQueued(),
                            snapshot.schedulerCompleted(),
                            snapshot.schedulerDiscarded(),
                            snapshot.measurementStartAccountedBytes()
                    );
                }
            }
            if (GiReceiverRuntime.isFrozenRequested()) {
                CompactPositionCarrierSafety.beginCarrierAwareDraw();
                try {
                    GiReceiverRuntime.FinalSnapshot snapshot = GiReceiverRuntime.admission()
                            .finalSnapshot(CompactPositionCarrierSafety.carrierWriteCount());
                    boolean carrierSafe = CompactPositionCarrierSafety.isSafe();
                    if (snapshot.state() != GiReceiverRuntime.AdmissionState.READY
                            || snapshot.carrierSkipCount() != 0L
                            || !carrierSafe
                            || snapshot.successfulCarrierWrites() <= 0L
                            || snapshot.drawnG5CarrierSlices() <= 0L
                            || !snapshot.terrainDrawEncoded()
                            || (GiTransportRuntime.isBenchmarkActive()
                            && !snapshot.benchmarkReceiptEmitted())) {
                        g5FinalFailure = snapshot.carrierSkipCount() != 0L
                                ? snapshot.lastCarrierSkipReason()
                                : !carrierSafe
                                ? CompactPositionCarrierSafety.conflictReason()
                                : snapshot.successfulCarrierWrites() <= 0L
                                ? "no exact G5 position carrier was written"
                                : snapshot.drawnG5CarrierSlices() <= 0L
                                ? "no resident G5 carrier slice reached the pinned Sodium batch"
                                : !snapshot.terrainDrawEncoded()
                                ? "no pinned Sodium terrain draw was encoded"
                                : !snapshot.benchmarkReceiptEmitted()
                                ? "warmup binding receipt was not emitted"
                                : snapshot.invalidReason();
                    } else {
                        String arm = GiReceiverRuntime.arm().name().toLowerCase(Locale.ROOT);
                        String field = GiReceiverRuntime.arm()
                                == com.metallum.client.gi.GiRuntimeStages.ReceiverArm.FIELD
                                ? "g4" : "zero";
                        Metallum.LOGGER.info(
                                "METALLUM_BENCHMARK EVENT=GI_G5_FINAL "
                                        + "state=READY carrier_skips=0 g5_carrier_writes={} "
                                        + "drawn_g5_carrier_slices={} status=PASS "
                                        + "arm={} field={} contract=4",
                                snapshot.successfulCarrierWrites(),
                                snapshot.drawnG5CarrierSlices(),
                                arm,
                                field
                        );
                        Metallum.LOGGER.info(
                                "METALLUM_BENCHMARK EVENT=COMPLETE segments={} measured_frames={} "
                                        + "framebuffer={}x{}",
                                this.sequence.size(),
                                this.sequence.size() * this.measureFrames,
                                this.targetWidth,
                                this.targetHeight
                        );
                        completeLogged = true;
                    }
                } finally {
                    CompactPositionCarrierSafety.endCarrierAwareDraw();
                }
            }
            if (g6FinalFailure != null) {
                fail(minecraft, "G6 final live census failed: " + g6FinalFailure);
                return;
            }
            if (g5FinalFailure != null) {
                fail(minecraft, "G5 final carrier census failed: " + g5FinalFailure);
                return;
            }
            if (!completeLogged) {
                Metallum.LOGGER.info(
                        "METALLUM_BENCHMARK EVENT=COMPLETE segments={} measured_frames={} "
                                + "framebuffer={}x{}",
                        this.sequence.size(),
                        this.sequence.size() * this.measureFrames,
                        this.targetWidth,
                        this.targetHeight
                );
            }
            finish(minecraft);
            return;
        }
        startSegment();
    }

    private String validateVisualProbeVideoArtifacts() {
        if (!this.visualProbeVideoEnabled) return null;
        int scheduled = 0;
        for (int frame = VISUAL_PROBE_VIDEO_START_FRAME;
             frame < VISUAL_PROBE_VIDEO_END_FRAME;
             frame += VISUAL_PROBE_VIDEO_STEP_FRAMES) scheduled++;
        if (scheduled != VISUAL_PROBE_VIDEO_MAX_SCHEDULED_FRAMES
                || this.visualProbeVideoCaptureCount < VISUAL_PROBE_VIDEO_MIN_CAPTURED_FRAMES
                || this.visualProbeVideoCaptureCount + this.visualProbeVideoSkippedPending
                + this.visualProbeVideoSkippedFixedCapture != scheduled) {
            return "GI visual motion preview did not meet its bounded capture and skip contract";
        }
        int priorFrame = -1;
        for (int index = 0; index < this.visualProbeVideoCaptureCount; index++) {
            int frame = this.visualProbeVideoFrames[index];
            String label = this.visualProbeVideoLabels[index];
            if (frame <= priorFrame || !visualProbeVideoFrameIsScheduled(
                    frame, VISUAL_PROBE_VIDEO_START_FRAME,
                    VISUAL_PROBE_VIDEO_END_FRAME, VISUAL_PROBE_VIDEO_STEP_FRAMES
            ) || this.route.visualProbe().captureIndex(frame) > 0 || label == null
                    || !label.startsWith("motion-")
                    || !Files.isRegularFile(this.visualImageProbeDirectory.resolve("motion")
                    .resolve(label + ".rgba16f.bin"))
                    || !Files.isRegularFile(this.visualImageProbeDirectory.resolve("motion")
                    .resolve(label + ".linear-rgba32f.bin"))
                    || !Files.isRegularFile(this.visualImageProbeDirectory.resolve("motion")
                    .resolve(label + ".image.json"))) {
                return "GI visual motion preview is missing a unique scheduled frame artifact";
            }
            priorFrame = frame;
        }
        return null;
    }

    private String visualProbeVideoFramesSummary() {
        StringBuilder summary = new StringBuilder();
        for (int index = 0; index < this.visualProbeVideoCaptureCount; index++) {
            if (index > 0) summary.append(',');
            summary.append(this.visualProbeVideoFrames[index]);
        }
        return summary.toString();
    }

    private long submitRouteServerCheck(final Minecraft minecraft, final boolean apply) {
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) {
            this.routeServerFailure = "benchmark route requires an integrated singleplayer server";
            return 0L;
        }
        if (!this.routeServerTaskPending.compareAndSet(false, true)) {
            return 0L;
        }
        long token = ++this.nextRouteServerToken;
        try {
            server.execute(() -> {
                try {
                    this.routeServerMismatch = applyAndVerifyServerRoute(server, apply);
                } catch (RuntimeException exception) {
                    this.routeServerFailure = "benchmark route server task failed: "
                            + exception.getClass().getSimpleName();
                    Metallum.LOGGER.error("METALLUM_BENCHMARK route server task failed", exception);
                } finally {
                    this.completedRouteServerToken = token;
                    this.routeServerTaskPending.set(false);
                }
            });
        } catch (RuntimeException exception) {
            this.routeServerTaskPending.set(false);
            this.routeServerFailure = "could not submit benchmark route server task: "
                    + exception.getClass().getSimpleName();
            Metallum.LOGGER.error("METALLUM_BENCHMARK route task submission failed", exception);
            return 0L;
        }
        return token;
    }

    private String applyAndVerifyServerRoute(
            final IntegratedServer server,
            final boolean apply
    ) {
        this.routeServerTicksFrozen = false;
        ServerLevel level = server.getLevel(this.route.dimension());
        ServerPlayer player = server.getPlayerList().getPlayer(this.route.playerUuid());
        Minecraft mc = Minecraft.getInstance();
        boolean clientDimensionMatches = mc.player != null && mc.player.level().dimension().equals(this.route.dimension());
        Metallum.LOGGER.info("METALLUM_BENCHMARK_DEBUG at=start level_exists={} player_exists={} server_dim={} server_paused={} ticks={} stageFrames={} server_frozen={} client_ready={}",
                level != null,
                player != null,
                player != null ? player.level().dimension().identifier().toString() : "null",
                server.isPaused(),
                server.getTickCount(),
                this.stageFrames,
                server.tickRateManager().isFrozen(),
                clientDimensionMatches
        );

        if (level == null) {
            Metallum.LOGGER.info("METALLUM_BENCHMARK_DEBUG early_return reason=level_null");
            return "benchmark dimension is unavailable";
        }
        if (player == null) {
            Metallum.LOGGER.info("METALLUM_BENCHMARK_DEBUG early_return reason=player_null");
            return "benchmark server player is unavailable";
        }
        if (!this.route.playerName().equals(player.getGameProfile().name())
                || !this.route.playerUuid().equals(player.getGameProfile().id())) {
            Metallum.LOGGER.info("METALLUM_BENCHMARK_DEBUG early_return reason=player_identity_mismatch expected_name={} actual_name={} expected_uuid={} actual_uuid={}",
                    this.route.playerName(), player.getGameProfile().name(), this.route.playerUuid(), player.getGameProfile().id());
            return "benchmark server player identity differs from the route";
        }

        Holder<WorldClock> clock = level.dimensionType().defaultClock().orElse(null);
        int chunkX = Mth.floor(this.route.x()) >> 4;
        int chunkZ = Mth.floor(this.route.z()) >> 4;
        if (apply) {
            level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, true);
            String denseCaveFailure = installDenseCaveStage0(level, this.route);
            if (denseCaveFailure != null) return denseCaveFailure;
            String visualProbeFailure = installVisualProbeRig(level, this.route.visualProbe());
            if (visualProbeFailure != null) return visualProbeFailure;
            String sssProbeFailure = installSssDiagnosticRig(level);
            if (sssProbeFailure != null) return sssProbeFailure;
            String netherPreparationFailure = prepareG6MatrixNetherChunk(server);
            if (netherPreparationFailure != null) return netherPreparationFailure;
            level.getGameRules().set(GameRules.ADVANCE_TIME, false, server);
            level.getGameRules().set(GameRules.ADVANCE_WEATHER, false, server);
            if (clock != null) {
                server.clockManager().setTotalTicks(clock, this.route.clockTicks());
                server.clockManager().setPaused(clock, true);
            }
            if ("rain".equals(this.route.weatherMode())) {
                server.setWeatherParameters(0, this.route.clearWeatherTicks(), true, false);
                level.setRainLevel(1.0f);
                if (mc.level != null) {
                    mc.execute(() -> mc.level.setRainLevel(1.0f));
                }
            } else {
                server.setWeatherParameters(this.route.clearWeatherTicks(), 0, false, false);
                level.setRainLevel(0.0f);
                if (mc.level != null) {
                    mc.execute(() -> mc.level.setRainLevel(0.0f));
                }
            }
            if (!player.level().dimension().equals(this.route.dimension())) {
                server.tickRateManager().setFrozen(false);
            }
            Metallum.LOGGER.info("METALLUM_BENCHMARK_DEBUG before_teleport player_dim={}", player.level().dimension().identifier().toString());
            boolean teleported = player.teleportTo(
                    level,
                    this.route.x(),
                    this.route.y(),
                    this.route.z(),
                    Set.<Relative>of(),
                    this.route.yaw(),
                    this.route.pitch(),
                    true
            );
            Metallum.LOGGER.info("METALLUM_BENCHMARK_DEBUG after_teleport player_dim={} teleported={}", player.level().dimension().identifier().toString(), teleported);
            if (!teleported) {
                return "server rejected the benchmark teleport";
            }
            player.setDeltaMovement(0.0, 0.0, 0.0);
            // Move the same-dimension player ticket before freezing simulation.
            // The ocean camera lies outside the spawn ticket's ticking area.
            if ("open-warm-ocean-v1".equals(this.route.routeId()) || isPregeneratedNether()) {
                level.getChunkSource().move(player);
            }
            // Freeze after the server-side transfer, without waiting for the client
            // to acknowledge its dimension. A live simulation tick can move fluids.
            if (isPregeneratedNether()) {
                server.tickRateManager().setFrozen(true);
            }
        }
        if (player.level().dimension().equals(this.route.dimension()) && clientDimensionMatches) {
            if (!server.tickRateManager().isFrozen()) {
                server.tickRateManager().setFrozen(true);
            }
            this.routeServerTicksFrozen = server.tickRateManager().isFrozen();
            if (!samePose(player)) {
                player.teleportTo(
                        level,
                        this.route.x(),
                        this.route.y(),
                        this.route.z(),
                        Set.<Relative>of(),
                        this.route.yaw(),
                        this.route.pitch(),
                        true
                );
                player.setDeltaMovement(0.0, 0.0, 0.0);
            }
        }
        return serverRouteMismatch(server, level, player, clock, chunkX, chunkZ);
    }

    private String installVisualProbeRig(
            final ServerLevel level,
            final VisualProbeConfig config
    ) {
        if (config == null) return null;
        if (!visualProbeConfigExact(config)) {
            return "GI visual probe rig configuration is not the tracked exact geometry";
        }
        for (int chunkX = VISUAL_PROBE_MIN_X >> 4; chunkX <= VISUAL_PROBE_MAX_X >> 4; chunkX++) {
            for (int chunkZ = VISUAL_PROBE_MIN_Z >> 4; chunkZ <= VISUAL_PROBE_MAX_Z >> 4; chunkZ++) {
                level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, true);
            }
        }
        for (BlockPos pos : BlockPos.betweenClosed(
                VISUAL_PROBE_MIN_X, VISUAL_PROBE_MIN_Y, VISUAL_PROBE_MIN_Z,
                VISUAL_PROBE_MAX_X, VISUAL_PROBE_MAX_Y, VISUAL_PROBE_MAX_Z
        )) {
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        }
        for (int x = VISUAL_PROBE_MIN_X; x <= VISUAL_PROBE_MAX_X; x++) {
            for (int z = VISUAL_PROBE_MIN_Z; z <= VISUAL_PROBE_MAX_Z; z++) {
                level.setBlock(new BlockPos(x, 74, z), visualProbeBlack().defaultBlockState(), Block.UPDATE_ALL);
                level.setBlock(new BlockPos(x, 82, z), visualProbeBlack().defaultBlockState(), Block.UPDATE_ALL);
            }
        }
        for (int y = 75; y <= 81; y++) {
            for (int x = VISUAL_PROBE_MIN_X; x <= VISUAL_PROBE_MAX_X; x++) {
                level.setBlock(new BlockPos(x, y, VISUAL_PROBE_MIN_Z), visualProbeBlack().defaultBlockState(), Block.UPDATE_ALL);
                level.setBlock(new BlockPos(x, y, VISUAL_PROBE_MAX_Z), visualProbeBlack().defaultBlockState(), Block.UPDATE_ALL);
            }
            for (int z = VISUAL_PROBE_MIN_Z; z <= VISUAL_PROBE_MAX_Z; z++) {
                level.setBlock(new BlockPos(VISUAL_PROBE_MIN_X, y, z), visualProbeBlack().defaultBlockState(), Block.UPDATE_ALL);
                level.setBlock(new BlockPos(VISUAL_PROBE_MAX_X, y, z), visualProbeBlack().defaultBlockState(), Block.UPDATE_ALL);
            }
        }
        level.setBlock(config.torchEpoch().position().below(), Blocks.GRASS_BLOCK.defaultBlockState(), Block.UPDATE_ALL);
        for (int y = 75; y <= 80; y++) {
            for (int z = -114; z <= -106; z++) {
                level.setBlock(new BlockPos(84, y, z), visualProbeReflector(config).defaultBlockState(), Block.UPDATE_ALL);
            }
            level.setBlock(new BlockPos(82, y, -110), visualProbeWhite().defaultBlockState(), Block.UPDATE_ALL);
        }
        level.setBlock(new BlockPos(81, 76, -111), visualProbeBlack().defaultBlockState(), Block.UPDATE_ALL);
        if (!visualProbeRigMatches(level, config)) {
            return "GI visual probe rig did not materialize exactly in the disposable route world";
        }
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=GI_VISUAL_PROBE_RIG_APPLIED route={} rig={} clone_only=true direct_path=OCCLUDED bounce_path=OPEN status=PASS",
                this.route.routeId(), config.rigId()
        );
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=GI_VISUAL_PROBE_VARIANT route={} rig={} reflector={} source={} source_state={} geometry=unchanged status=PASS",
                this.route.routeId(), config.rigId(), config.reflector(),
                config.sourceEnabled() ? "on" : "off", config.sourceEnabled() ? "torch-at-frame300" : "air-confirmed-at-frame300"
        );
        return null;
    }

    /**
     * Build the Stage 0 glow-berry cave only in the runner's disposable fixture clone. The
     * source fixture stays immutable and the route ID is the explicit opt-in. The room uses
     * 24 emitting cave-vine states arranged as eight three-block vines around one fixed camera.
     */
    private String installDenseCaveStage0(final ServerLevel level, final RouteConfig route) {
        if (!route.routeId().startsWith(DENSE_CAVE_STAGE0_ROUTE_PREFIX)) return null;
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=DENSE_CAVE_STAGE0_PREP_BEGIN route={} fixture={} fixture_sha256={} dimension={} pose=[{},{},{}]",
                route.routeId(), route.fixtureId(), route.fixtureSha256(), route.dimensionName(),
                route.x(), route.y(), route.z()
        );
        if (!DENSE_CAVE_STAGE0_FIXTURE_ID.equals(route.fixtureId())
                || !DENSE_CAVE_STAGE0_FIXTURE_SHA256.equals(route.fixtureSha256())
                || !Level.OVERWORLD.equals(route.dimension())
                || Double.compare(route.x(), 103.5D) != 0
                || Double.compare(route.y(), 48.0D) != 0
                || Double.compare(route.z(), -104.5D) != 0) {
            return "Stage 0 dense-cave route differs from its fixed overworld camera pose";
        }

        final int minX = 100;
        final int maxX = 106;
        final int minY = 47;
        final int maxY = 53;
        final int minZ = -107;
        final int maxZ = -101;
        for (int chunkX = minX >> 4; chunkX <= maxX >> 4; chunkX++) {
            for (int chunkZ = minZ >> 4; chunkZ <= maxZ >> 4; chunkZ++) {
                level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, true);
            }
        }

        BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
        BlockState stone = Blocks.STONE.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();
        int bulkUpdateFlags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        for (int x = 101; x <= 105; x++) {
            for (int y = 48; y <= 52; y++) {
                for (int z = -106; z <= -102; z++) {
                    cursor.set(x, y, z);
                    if (!setBenchmarkBlock(level, cursor, air, bulkUpdateFlags)) {
                        return "Stage 0 dense-cave interior clearing was rejected";
                    }
                }
            }
        }
        BlockState cobblestone = Blocks.COBBLESTONE.defaultBlockState();
        BlockState deepslate = Blocks.DEEPSLATE.defaultBlockState();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (!setBenchmarkBlock(level, new BlockPos(x, minY, z), cobblestone, bulkUpdateFlags)
                        || !setBenchmarkBlock(level, new BlockPos(x, maxY, z), deepslate, bulkUpdateFlags)) {
                    return "Stage 0 dense-cave floor or ceiling placement was rejected";
                }
            }
        }
        for (int y = 48; y <= 52; y++) {
            for (int z = -106; z <= -102; z++) {
                if (!setBenchmarkBlock(level, new BlockPos(minX, y, z), stone, bulkUpdateFlags)
                        || !setBenchmarkBlock(level, new BlockPos(maxX, y, z), stone, bulkUpdateFlags)) {
                    return "Stage 0 dense-cave side-wall placement was rejected";
                }
            }
            for (int x = 101; x <= 105; x++) {
                if (!setBenchmarkBlock(level, new BlockPos(x, y, minZ), stone, bulkUpdateFlags)
                        || !setBenchmarkBlock(level, new BlockPos(x, y, maxZ), stone, bulkUpdateFlags)) {
                    return "Stage 0 dense-cave end-wall placement was rejected";
                }
            }
        }

        int emittingVineStates = 0;
        int[][] vineRoots = {
                {101, -106}, {103, -106}, {105, -106},
                {101, -104},                 {105, -104},
                {101, -102}, {103, -102}, {105, -102},
        };
        BlockState vineHead = Blocks.CAVE_VINES.defaultBlockState()
                .setValue(CaveVines.BERRIES, true);
        BlockState vineBody = Blocks.CAVE_VINES_PLANT.defaultBlockState()
                .setValue(CaveVines.BERRIES, true);
        for (int[] root : vineRoots) {
            BlockPos head = new BlockPos(root[0], 52, root[1]);
            if (!level.getBlockState(head).isAir() || !vineHead.canSurvive(level, head)
                    || !setBenchmarkBlock(level, head, vineHead, Block.UPDATE_ALL)) {
                return "Stage 0 glow-berry vine head did not survive at " + head;
            }
            emittingVineStates++;
            for (int y = 51; y >= 50; y--) {
                BlockPos body = new BlockPos(root[0], y, root[1]);
                if (!level.getBlockState(body).isAir() || !vineBody.canSurvive(level, body)
                        || !setBenchmarkBlock(level, body, vineBody, Block.UPDATE_ALL)) {
                    return "Stage 0 glow-berry vine body did not survive at " + body;
                }
                emittingVineStates++;
            }
        }
        if (emittingVineStates != 24
                || !level.getBlockState(new BlockPos(103, 48, -105)).isAir()
                || !level.getBlockState(new BlockPos(103, 49, -105)).isAir()) {
            return "Stage 0 dense-cave postcondition failed";
        }
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=DENSE_CAVE_STAGE0_PREPARED route={} fixture={} bounds={},{},{}..{},{},{} cavity=101,48,-106..105,52,-102 berry_vines=8 emitting_states={} clone_only=true status=PASS",
                route.routeId(), route.fixtureId(), minX, minY, minZ, maxX, maxY, maxZ,
                emittingVineStates
        );
        return null;
    }

    private static boolean setBenchmarkBlock(
            final ServerLevel level,
            final BlockPos position,
            final BlockState state,
            final int updateFlags
    ) {
        return level.getBlockState(position).equals(state)
                || level.setBlock(position, state, updateFlags);
    }

    private static boolean visualProbeRigMatches(final Level level, final VisualProbeConfig config) {
        if (level == null || !visualProbeConfigExact(config)
                || !level.getBlockState(config.torchEpoch().position().below()).is(Blocks.GRASS_BLOCK)) {
            return false;
        }
        for (int y = 75; y <= 80; y++) {
            for (int z = -114; z <= -106; z++) {
                if (!level.getBlockState(new BlockPos(84, y, z)).is(visualProbeReflector(config))) return false;
            }
            if (!level.getBlockState(new BlockPos(82, y, -110)).is(visualProbeWhite())) return false;
        }
        if (!level.getBlockState(new BlockPos(81, 76, -111)).is(visualProbeBlack())) return false;
        return visualProbeOneBouncePathIsSeparated();
    }

    /** Builds a small foliage/shadow rig only inside the runner's disposable CoW route clone. */
    private String installSssDiagnosticRig(final ServerLevel level) {
        if (!SSS_DIAGNOSTIC_ROUTE_ID.equals(this.route.routeId())) return null;
        if (!"hdrtest-static-v1".equals(this.route.fixtureId())
                || Double.compare(this.route.x(), 86.1241372798128D) != 0
                || Double.compare(this.route.y(), 74.0D) != 0
                || Double.compare(this.route.z(), -95.57730763953901D) != 0
                || Float.compare(this.route.yaw(), 90.0F) != 0
                || Float.compare(this.route.pitch(), 2.0F) != 0
                || this.route.clockTicks() != 10000L) {
            return "SSS diagnostic route differs from its fixed isolated backlight contract";
        }
        for (int chunkX = SSS_PROBE_MIN_X >> 4; chunkX <= SSS_PROBE_MAX_X >> 4; chunkX++) {
            for (int chunkZ = SSS_PROBE_MIN_Z >> 4; chunkZ <= SSS_PROBE_MAX_Z >> 4; chunkZ++) {
                level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, true);
            }
        }

        Block leaves = registeredBenchmarkBlock("oak_leaves");
        Block shortGrass = registeredBenchmarkBlock("short_grass");
        Block grassBlock = registeredBenchmarkBlock("grass_block");
        Block opaqueControl = registeredBenchmarkBlock("quartz_block");
        Block opaqueBlocker = registeredBenchmarkBlock("stone");
        for (BlockPos pos : BlockPos.betweenClosed(
                SSS_PROBE_MIN_X, SSS_PROBE_MIN_Y, SSS_PROBE_MIN_Z,
                SSS_PROBE_MAX_X, SSS_PROBE_MAX_Y, SSS_PROBE_MAX_Z
        )) {
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        }
        // A small grass-block plinth gives each sample a stable opaque background.
        for (int x = 77; x <= 79; x++) {
            for (int z = -100; z <= -90; z++) {
                level.setBlock(new BlockPos(x, 73, z), grassBlock.defaultBlockState(), Block.UPDATE_ALL);
            }
        }
        // Open and blocked isolated leaves. Light travels from -X. The elevated baffle
        // stays above the camera's sightline while shading its matching sample from above.
        for (int z : new int[] {-99, -97, -95}) {
            level.setBlock(new BlockPos(78, 74, z), grassBlock.defaultBlockState(), Block.UPDATE_ALL);
        }
        level.setBlock(new BlockPos(78, 75, -99), leaves.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(78, 75, -97), leaves.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(78, 75, -95), opaqueControl.defaultBlockState(), Block.UPDATE_ALL);
        for (int z : new int[] {-97, -91}) {
            level.setBlock(new BlockPos(76, 77, z), opaqueBlocker.defaultBlockState(), Block.UPDATE_ALL);
        }
        // Open and blocked short-grass clumps, each on a vanilla grass block.
        level.setBlock(new BlockPos(78, 73, -93), grassBlock.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(78, 74, -93), shortGrass.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(78, 73, -91), grassBlock.defaultBlockState(), Block.UPDATE_ALL);
        level.setBlock(new BlockPos(78, 74, -91), shortGrass.defaultBlockState(), Block.UPDATE_ALL);

        if (!level.getBlockState(new BlockPos(78, 75, -99)).is(leaves)
                || !level.getBlockState(new BlockPos(78, 75, -97)).is(leaves)
                || !level.getBlockState(new BlockPos(78, 75, -95)).is(opaqueControl)
                || !level.getBlockState(new BlockPos(78, 74, -93)).is(shortGrass)
                || !level.getBlockState(new BlockPos(78, 74, -91)).is(shortGrass)
                || !level.getBlockState(new BlockPos(76, 77, -97)).is(opaqueBlocker)
                || !level.getBlockState(new BlockPos(76, 77, -91)).is(opaqueBlocker)) {
            return "SSS diagnostic foliage/grass rig failed block-state verification in the disposable clone";
        }
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=SSS_DIAGNOSTIC_RIG_APPLIED route={} clone_only=true "
                        + "sun_direction=world_-X open_leaf=78,75,-99 blocked_leaf=78,75,-97 "
                        + "opaque_control=78,75,-95 open_short_grass=78,74,-93 "
                        + "blocked_short_grass=78,74,-91 blockers=minecraft:stone@x76y77 "
                        + "status=PASS",
                this.route.routeId()
        );
        return null;
    }

    private String prepareG6MatrixNetherChunk(final IntegratedServer server) {
        G6MatrixConfig config = this.route.g6Matrix();
        if (config == null || this.g6MatrixNetherPrepared) return null;
        ServerLevel nether = server.getLevel(Level.NETHER);
        if (nether == null) return "G6 matrix Nether dimension is unavailable during preparation";
        int chunkX = Mth.floor(config.netherX()) >> 4;
        int chunkZ = Mth.floor(config.netherZ()) >> 4;
        long chunkKey = ChunkPos.pack(chunkX, chunkZ);
        boolean alreadyForced = nether.getForceLoadedChunks().contains(chunkKey);
        if (!alreadyForced) {
            if (!nether.setChunkForced(chunkX, chunkZ, true)) {
                return "G6 matrix Nether target chunk could not be forced before measurement";
            }
            this.g6MatrixNetherChunkForcedByBenchmark = true;
        }
        this.g6MatrixNetherChunkX = chunkX;
        this.g6MatrixNetherChunkZ = chunkZ;
        nether.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, true);
        if (nether.getChunkSource().getChunkNow(chunkX, chunkZ) == null) {
            return "G6 matrix Nether target chunk is not FULL after preparation";
        }
        this.g6MatrixNetherPrepared = true;
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_NETHER_PREPARE route={} "
                        + "target={},{},{} chunk={},{} full=true forced=true status=PASS",
                this.route.routeId(), Mth.floor(config.netherX()), Mth.floor(config.netherY()),
                Mth.floor(config.netherZ()), chunkX, chunkZ
        );
        return null;
    }

    static boolean shouldEmitServerTicksFrozenEvidence(
            final boolean routeApplyLogged,
            final boolean evidenceLogged,
            final boolean serverTicksFrozen
    ) {
        return routeApplyLogged && !evidenceLogged && serverTicksFrozen;
    }

    static boolean isFrozenG4Sequence(final List<BenchmarkScalingMode> sequence) {
        return sequence != null && sequence.size() == 1
                && sequence.getFirst() == BenchmarkScalingMode.OFF;
    }

    private String serverRouteMismatch(
            final IntegratedServer server,
            final ServerLevel level,
            final ServerPlayer player,
            final Holder<WorldClock> clock,
            final int chunkX,
            final int chunkZ
    ) {
        if (!player.level().dimension().equals(this.route.dimension())) {
            if (this.stageFrames % 60 == 0) {
                Metallum.LOGGER.info("METALLUM_BENCHMARK SERVER_DIMENSION_MISMATCH expected={} found={}", this.route.dimension().identifier(), player.level().dimension().identifier());
            }
            return "server player is in a different dimension";
        }
        if (this.route.l6DynamicShadow() == null && !samePose(player)) {
            return "server player pose differs from the route (expected "
                    + routePose() + ", found " + entityPose(player) + ")";
        }
        if (!server.tickRateManager().isFrozen()) {
            return "server simulation ticks are not frozen";
        }
        if (level.getGameRules().get(GameRules.ADVANCE_TIME)
                || level.getGameRules().get(GameRules.ADVANCE_WEATHER)) {
            return "benchmark time or weather gamerule is advancing";
        }
        if (clock != null) {
            ClockState clockState = server.clockManager().packState().clocks().get(clock);
            if (clockState == null
                    || !clockState.paused()
                    || clockState.totalTicks() != this.route.clockTicks()) {
                return "server clock differs from the paused route clock";
            }
        }
        if ("rain".equals(this.route.weatherMode())) {
            if (!level.getWeatherData().isRaining()
                    || level.getWeatherData().isThundering()) {
                return "server weather is not frozen rain";
            }
        } else {
            if (level.getWeatherData().isRaining()
                    || level.getWeatherData().isThundering()
                    || level.getWeatherData().getClearWeatherTime() != this.route.clearWeatherTicks()
                    || level.getRainLevel(1.0f) != 0.0f
                    || level.getThunderLevel(1.0f) != 0.0f) {
                return "server weather is not frozen and clear";
            }
        }
        String workloadMismatch = serverWorkloadStateMismatch(level);
        if (workloadMismatch != null) {
            return workloadMismatch;
        }
        ChunkPos center = new ChunkPos(chunkX, chunkZ);
        if (level.getChunkSource().getChunkNow(chunkX, chunkZ) == null
                || !level.areEntitiesActuallyLoadedAndTicking(center)) {
            return "server route chunk is not fully ticking";
        }
        return null;
    }

    private boolean isPregeneratedNether() {
        return "nether-lava-pregenerated-v1".equals(this.route.routeId());
    }

    // Check network completeness before starting the 120-frame stability window.
    // Sodium's terrain-ready signal alone only checks its current mesh build queue.
    private boolean netherColumnsReady(final Minecraft minecraft, final int cx, final int cz) {
        int radius = this.expectedRenderDistance;
        var source = minecraft.level.getChunkSource();
        int expected = 0;
        int loaded = 0;
        for (int z = cz - radius - 1; z <= cz + radius + 1; z++) {
            for (int x = cx - radius - 1; x <= cx + radius + 1; x++) {
                if (!net.minecraft.server.level.ChunkTrackingView.isWithinDistance(
                        cx, cz, radius, x, z, true)) continue;
                expected++;
                if (source.getChunk(x, z, ChunkStatus.FULL, false) != null) loaded++;
            }
        }
        this.netherLoadedColumns = loaded;
        this.netherExpectedColumns = expected;
        return loaded == expected && expected > 0;
    }

    private String clientRouteMismatch(
            final Minecraft minecraft,
            final boolean requireTerrainReady
    ) {
        String identityMismatch = clientIdentityMismatch(minecraft);
        if (identityMismatch != null) {
            return identityMismatch;
        }
        String runtimeMismatch = runtimeSettingsMismatch(minecraft);
        if (runtimeMismatch != null) {
            return runtimeMismatch;
        }
        if (minecraft.options.getCameraType() != CameraType.FIRST_PERSON
                || minecraft.getCameraEntity() != minecraft.player) {
            return "client camera is not fixed to first person";
        }
        if (!minecraft.player.level().dimension().equals(this.route.dimension())) {
            if (this.stageFrames % 60 == 0) {
                Metallum.LOGGER.info("METALLUM_BENCHMARK CLIENT_DIMENSION_MISMATCH expected={} found={}", this.route.dimension().identifier(), minecraft.player.level().dimension().identifier());
            }
            return "client player is in a different dimension";
        }
        if (!samePose(minecraft.player)) {
            return "client player pose differs from the route (expected "
                    + routePose() + ", found " + entityPose(minecraft.player) + ")";
        }
        if (minecraft.level.dimensionType().defaultClock().isPresent()
                && minecraft.level.getDefaultClockTime() != this.route.clockTicks()) {
            return "client clock differs from the route";
        }
        if (!minecraft.level.tickRateManager().isFrozen()) {
            return "client simulation ticks are not frozen";
        }
        if ("rain".equals(this.route.weatherMode())) {
            if (!minecraft.level.isRaining()) {
                return "client weather is not rain";
            }
        } else {
            if (minecraft.level.getRainLevel(1.0f) != 0.0f
                    || minecraft.level.getThunderLevel(1.0f) != 0.0f) {
                return "client weather is not clear";
            }
        }
        String workloadMismatch = clientWorkloadStateMismatch(minecraft);
        if (workloadMismatch != null) {
            return workloadMismatch;
        }
        if (requireTerrainReady) {
            int chunkX = Mth.floor(this.route.x()) >> 4;
            int chunkZ = Mth.floor(this.route.z()) >> 4;
            if (minecraft.level.getChunkSource().getChunk(
                    chunkX,
                    chunkZ,
                    ChunkStatus.FULL,
                    false
            ) == null) {
                return "client route chunk is not full";
            }
            if (isPregeneratedNether() && !netherColumnsReady(minecraft, chunkX, chunkZ)) {
                return "Nether client tracking footprint is incomplete " + this.netherLoadedColumns
                        + "/" + this.netherExpectedColumns;
            }
            if (!minecraft.levelRenderer.hasRenderedAllSections()) {
                return "client terrain is not fully rendered";
            }
        }
        return null;
    }

    private String serverWorkloadStateMismatch(final ServerLevel level) {
        VisualProbeConfig visualProbe = this.route.visualProbe();
        if (visualProbe != null && !visualProbeRigMatches(level, visualProbe)) {
            return "GI visual probe server geometry differs from the tracked rig";
        }
        G6MatrixConfig matrix = this.route.g6Matrix();
        if (matrix != null) {
            return level.getBlockState(matrix.lavaPosition()).is(Blocks.AIR)
                    ? null : "G6 matrix lava position differs from its air boundary state";
        }
        TorchEpochConfig config = this.route.torchEpoch();
        if (config == null) {
            return null;
        }
        BlockPos position = config.position();
        if (!level.getBlockState(position.below()).is(Blocks.GRASS_BLOCK)) {
            return "TORCH_EPOCH server support block differs from grass_block";
        }
        if (config.removesTorch() && this.torchEpochRemovedLogged) {
            return level.getBlockState(position).is(Blocks.AIR)
                    ? null
                    : "TORCH_TOGGLE server final block differs from air";
        }
        if (this.torchEpochAppliedLogged) {
            return level.getBlockState(position).is(Blocks.TORCH)
                    ? null
                    : "TORCH_EPOCH server block differs from torch";
        }
        return level.getBlockState(position).is(Blocks.AIR)
                ? null
                : "TORCH_EPOCH server initial block differs from air";
    }

    private String clientWorkloadStateMismatch(final Minecraft minecraft) {
        VisualProbeConfig visualProbe = this.route.visualProbe();
        if (visualProbe != null && !visualProbeRigMatches(minecraft.level, visualProbe)) {
            return "GI visual probe client geometry differs from the tracked rig";
        }
        if (this.route.g6Matrix() != null) {
            if (!this.g6MatrixReady || !minecraft.player.getMainHandItem().is(Items.TORCH)
                    || this.l6ProbeEntities.size() != 1) {
                return "G6 matrix did not retain its camera-independent sources";
            }
            ItemEntity probe = this.l6ProbeEntities.getFirst();
            if (probe.isRemoved() || probe.level() != minecraft.level
                    || !probe.getItem().is(Items.TORCH)) {
                return "G6 matrix entity source is absent from the current route level";
            }
            return null;
        }
        L6DynamicShadowConfig l6 = this.route.l6DynamicShadow();
        if (l6 != null) {
            if (!this.l6DynamicReady || !minecraft.player.getMainHandItem().is(Items.TORCH)) {
                return "L6 dynamic route did not retain the held torch";
            }
            if (this.l6ProbeEntities.size() != l6.probeCount()) {
                return "L6 dynamic route probe count differs from the route";
            }
            for (ItemEntity probe : this.l6ProbeEntities) {
                if (probe.isRemoved() || probe.level() != minecraft.level
                        || !probe.getItem().is(Items.TORCH)) {
                    return "L6 dynamic route probe state differs from the route";
                }
            }
            return null;
        }
        TorchEpochConfig config = this.route.torchEpoch();
        if (config == null) {
            return null;
        }
        BlockPos position = config.position();
        if (!minecraft.level.getBlockState(position.below()).is(Blocks.GRASS_BLOCK)) {
            return "TORCH_EPOCH client support block differs from grass_block";
        }
        if (config.removesTorch() && this.torchEpochRemovedLogged) {
            return minecraft.level.getBlockState(position).is(Blocks.AIR)
                    ? null
                    : "TORCH_TOGGLE client final block differs from air";
        }
        if (this.torchEpochAppliedLogged) {
            return minecraft.level.getBlockState(position).is(Blocks.TORCH)
                    ? null
                    : "TORCH_EPOCH client block differs from torch";
        }
        return minecraft.level.getBlockState(position).is(Blocks.AIR)
                ? null
                : "TORCH_EPOCH client initial block differs from air";
    }

    private String ensureL6DynamicShadowReady(final Minecraft minecraft) {
        L6DynamicShadowConfig config = this.route.l6DynamicShadow();
        if (config == null || this.l6DynamicReady) {
            return null;
        }
        if (minecraft.player == null || minecraft.level == null) {
            return "L6 dynamic route requires a client player and level";
        }
        try {
            this.l6OriginalMainHand = minecraft.player.getMainHandItem().copy();
            this.l6OriginalMainHandCaptured = true;
            minecraft.player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.TORCH));
            for (int index = 0; index < config.probeCount(); index++) {
                ItemEntity probe = new ItemEntity(
                        minecraft.level,
                        config.probeOriginX(),
                        config.probeOriginY(),
                        config.probeOriginZ(),
                        new ItemStack(Items.TORCH),
                        0.0,
                        0.0,
                        0.0
                );
                probe.setUUID(UUID.nameUUIDFromBytes(
                        ("metallum-l6-probe-" + index).getBytes(StandardCharsets.UTF_8)
                ));
                // ClientLevel.addEntity consumes a network-assigned non-zero ID. Benchmark-only
                // probes never cross the server boundary, so reserve a deterministic high range
                // and fail if another client entity unexpectedly occupies it.
                int probeId = 2_000_000_000 - index;
                if (minecraft.level.getEntity(probeId) != null
                        || minecraft.level.getEntity(probe.getUUID()) != null) {
                    throw new IllegalStateException("L6 benchmark probe identity collision");
                }
                probe.setId(probeId);
                probe.setNoGravity(true);
                probe.setDeltaMovement(0.0, 0.0, 0.0);
                minecraft.level.addEntity(probe);
                this.l6ProbeEntities.add(probe);
            }
            this.l6DynamicReady = true;
            this.l6MotionFrame = 0;
            applyL6DynamicShadowMotion(minecraft, 0);
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=L6_DYNAMIC_READY route={} held=minecraft:torch probes={} orbit_period={} probe_period={}",
                    this.route.routeId(),
                    config.probeCount(),
                    config.orbitPeriodFrames(),
                    config.probePeriodFrames()
            );
            return null;
        } catch (RuntimeException exception) {
            clearL6DynamicShadowRoute(minecraft);
            Metallum.LOGGER.error("L6 dynamic benchmark-route setup failed", exception);
            return "L6 dynamic route setup failed: " + exception.getClass().getSimpleName();
        }
    }

    private String ensureG6MatrixReady(final Minecraft minecraft) {
        G6MatrixConfig config = this.route.g6Matrix();
        if (config == null || this.g6MatrixReady) {
            return null;
        }
        if (minecraft.player == null || minecraft.level == null) {
            return "G6 matrix requires a client player and level";
        }
        try {
            this.l6OriginalMainHand = minecraft.player.getMainHandItem().copy();
            this.l6OriginalMainHandCaptured = true;
            minecraft.player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.TORCH));
            ItemEntity probe = new ItemEntity(
                    minecraft.level,
                    config.entityX(), config.entityY(), config.entityZ(),
                    new ItemStack(Items.TORCH), 0.0, 0.0, 0.0
            );
            probe.setUUID(UUID.nameUUIDFromBytes(
                    "metallum-g6-matrix-probe".getBytes(StandardCharsets.UTF_8)
            ));
            int probeId = 1_999_999_900;
            if (minecraft.level.getEntity(probeId) != null
                    || minecraft.level.getEntity(probe.getUUID()) != null) {
                throw new IllegalStateException("G6 matrix probe identity collision");
            }
            probe.setId(probeId);
            probe.setNoGravity(true);
            probe.setDeltaMovement(0.0, 0.0, 0.0);
            minecraft.level.addEntity(probe);
            this.l6ProbeEntities.add(probe);
            this.g6MatrixReady = true;
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_SOURCES route={} local_emitters_only={} dynamic_emitters={}",
                    this.route.routeId(), GiEnvironmentSource.localEmittersOnlyRequested(),
                    GiDynamicSourceCollector.dynamicEmittersRequested()
            );
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_READY route={} "
                            + "held=minecraft:torch entity=minecraft:torch entity_id={} status=PASS",
                    this.route.routeId(), probeId
            );
            return null;
        } catch (RuntimeException exception) {
            clearL6DynamicShadowRoute(minecraft);
            this.g6MatrixReady = false;
            Metallum.LOGGER.error("G6 matrix source setup failed", exception);
            return "G6 matrix source setup failed: " + exception.getClass().getSimpleName();
        }
    }

    private void driveL6DynamicShadow(final Minecraft minecraft) {
        if (!this.l6DynamicReady || this.route.l6DynamicShadow() == null) {
            return;
        }
        this.l6MotionFrame++;
        applyL6DynamicShadowMotion(minecraft, this.l6MotionFrame);
    }

    private void driveG6Matrix(final Minecraft minecraft) {
        G6MatrixConfig config = this.route.g6Matrix();
        if (config == null || !this.g6MatrixReady) return;
        if (this.g6MatrixServerFailure != null) {
            fail(minecraft, this.g6MatrixServerFailure);
            return;
        }
        pollG6MatrixServerAction(minecraft);
        pollG6MatrixResourceReload(minecraft);
        if (this.stage != Stage.RUNNING) return;
        if (this.g6MatrixAwaitingRecovery != null && this.measuredFrames % 10 == 0) {
            pollG6MatrixRecovery(minecraft);
            if (this.stage != Stage.RUNNING) return;
        }

        int frame = this.measuredFrames;
        if (frame == config.orbitStartFrame()) {
            GiLiveRuntime.FinalSnapshot snapshot = requireCleanG6MatrixSnapshot(
                    minecraft, "ORBIT_BEGIN"
            );
            if (snapshot == null) return;
            this.g6MatrixOrbitFieldGeneration = snapshot.fieldGeneration();
            this.g6MatrixOrbitBlockSamples = snapshot.blockSamples();
            this.g6MatrixOrbitStaticSourceSamples = snapshot.staticSourceSamples();
            this.g6MatrixOrbitScrollSamples = snapshot.scrollSamples();
            this.g6MatrixOrbitFullResetSamples = snapshot.fullResetSamples();
            this.g6MatrixOrbitStarted = true;
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_EVENT route={} "
                            + "action=ORBIT_BEGIN measured_frame={} field_generation={} "
                            + "block_samples={} static_source_samples={} scroll_samples={} "
                            + "full_reset_samples={} status=PASS",
                    this.route.routeId(), frame, this.g6MatrixOrbitFieldGeneration,
                    this.g6MatrixOrbitBlockSamples, this.g6MatrixOrbitStaticSourceSamples,
                    this.g6MatrixOrbitScrollSamples, this.g6MatrixOrbitFullResetSamples
            );
        }
        if (this.g6MatrixOrbitStarted && frame >= config.orbitStartFrame()
                && frame < config.orbitEndFrame() && minecraft.player != null) {
            double phase = Math.TAU * (frame - config.orbitStartFrame())
                    / config.orbitPeriodFrames();
            float yaw = this.route.yaw()
                    + config.orbitYawAmplitudeDegrees() * (float) Math.sin(phase);
            float pitch = Mth.clamp(
                    this.route.pitch()
                            + config.orbitPitchAmplitudeDegrees() * (float) Math.sin(phase),
                    -90.0F, 90.0F
            );
            minecraft.player.setYRot(yaw);
            minecraft.player.setXRot(pitch);
            minecraft.player.yRotO = yaw;
            minecraft.player.xRotO = pitch;
        }
        if (frame == config.orbitEndFrame()) {
            restoreG6MatrixPose(minecraft);
            GiLiveRuntime.FinalSnapshot snapshot = requireCleanG6MatrixSnapshot(
                    minecraft, "ORBIT_END"
            );
            if (snapshot == null) return;
            if (!this.g6MatrixOrbitStarted || !g6MatrixOrbitStable(
                    this.g6MatrixOrbitFieldGeneration, snapshot.fieldGeneration(),
                    this.g6MatrixOrbitBlockSamples, snapshot.blockSamples(),
                    this.g6MatrixOrbitStaticSourceSamples, snapshot.staticSourceSamples(),
                    this.g6MatrixOrbitScrollSamples, snapshot.scrollSamples(),
                    this.g6MatrixOrbitFullResetSamples, snapshot.fullResetSamples()
            )) {
                fail(minecraft, "G6 matrix camera orbit changed stationary-source field/latency identity");
                return;
            }
            this.g6MatrixReceiptMask |= G6_MATRIX_RECEIPT_ORBIT;
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_EVENT route={} "
                            + "action=ORBIT_END measured_frame={} baseline_generation={} "
                            + "field_generation={} block_samples={} static_source_samples={} "
                            + "scroll_samples={} full_reset_samples={} status=PASS",
                    this.route.routeId(), frame, this.g6MatrixOrbitFieldGeneration,
                    snapshot.fieldGeneration(), snapshot.blockSamples(),
                    snapshot.staticSourceSamples(), snapshot.scrollSamples(),
                    snapshot.fullResetSamples()
            );
        }

        if (frame == config.lavaApplyFrame()) {
            GiLiveRuntime.FinalSnapshot snapshot = requireCleanG6MatrixSnapshot(
                    minecraft, "LAVA_APPLY"
            );
            if (snapshot == null) return;
            requestG6MatrixServerAction(
                    minecraft, G6MatrixServerAction.LAVA_APPLY, frame, snapshot
            );
        } else if (frame == config.lavaRemoveFrame()) {
            GiLiveRuntime.FinalSnapshot snapshot = requireCleanG6MatrixSnapshot(
                    minecraft, "LAVA_REMOVE"
            );
            if (snapshot == null) return;
            requestG6MatrixServerAction(
                    minecraft, G6MatrixServerAction.LAVA_REMOVE, frame, snapshot
            );
        } else if (frame == config.chunkReloadFrame()) {
            GiLiveRuntime.FinalSnapshot snapshot = requireCleanG6MatrixSnapshot(
                    minecraft, "CHUNK_RELOAD"
            );
            if (snapshot == null) return;
            minecraft.levelExtractor.allChanged();
            this.g6MatrixChunkReloadRequested = true;
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_EVENT route={} "
                            + "action=CHUNK_RELOAD requested_frame={} measured_frame={} status=PASS",
                    this.route.routeId(), frame, frame
            );
            beginG6MatrixTerrainRecovery(
                    "CHUNK_RELOAD", frame, snapshot, G6_MATRIX_RECEIPT_CHUNK_RELOAD
            );
        } else if (frame >= config.resourceReloadFrame() && !this.g6MatrixResourceReloadRequested) {
            // F3+A can finish before a late chunk publishes its outer lights.
            // Serialize the next reload behind those writes without moving
            // the requested frame, recovery deadline or following actions.
            int requestedFrame = config.resourceReloadFrame();
            if (g6MatrixPreActionCleanWaitExpired(frame, requestedFrame)) {
                logG6MatrixPendingRecovery(minecraft, "RESOURCE_RELOAD");
                fail(minecraft, "G6 matrix action RESOURCE_RELOAD exceeded its bounded pre-action wait");
                return;
            }
            GiLiveRuntime.FinalSnapshot snapshot = cleanG6MatrixSnapshotOrNull();
            if (snapshot == null) return;
            if (frame > requestedFrame) {
                Metallum.LOGGER.info("METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_PRE_ACTION_WAIT route={} "
                                + "action=RESOURCE_RELOAD requested_frame={} measured_frame={} "
                                + "waited_frames={} ready_mask=7 build_in_flight=false status=PASS",
                        this.route.routeId(), requestedFrame, frame, frame - requestedFrame);
            }
            this.g6MatrixResourceReloadRequested = true;
            this.g6MatrixResourceReload = minecraft.reloadResourcePacks();
            beginG6MatrixRecovery(
                    "RESOURCE_RELOAD", requestedFrame, snapshot, G6_MATRIX_LATENCY_FULL_RESET,
                    G6_MATRIX_RECEIPT_RESOURCE_RELOAD, false
            );
            captureG6MatrixTerrainRecoveryBaseline(snapshot);
        } else if (frame == config.dayFrame()) {
            GiLiveRuntime.FinalSnapshot snapshot = requireCleanG6MatrixSnapshot(minecraft, "DAY");
            if (snapshot == null) return;
            requestG6MatrixServerAction(
                    minecraft, G6MatrixServerAction.DAY, frame, snapshot
            );
        } else if (frame == config.nightFrame()) {
            GiLiveRuntime.FinalSnapshot snapshot = requireCleanG6MatrixSnapshot(minecraft, "NIGHT");
            if (snapshot == null) return;
            requestG6MatrixServerAction(
                    minecraft, G6MatrixServerAction.NIGHT, frame, snapshot
            );
        } else if (frame == config.rainFrame()) {
            GiLiveRuntime.FinalSnapshot snapshot = requireCleanG6MatrixSnapshot(minecraft, "RAIN");
            if (snapshot == null) return;
            requestG6MatrixServerAction(
                    minecraft, G6MatrixServerAction.RAIN, frame, snapshot
            );
        } else if (frame == config.clearFrame()) {
            GiLiveRuntime.FinalSnapshot snapshot = requireCleanG6MatrixSnapshot(minecraft, "CLEAR");
            if (snapshot == null) return;
            requestG6MatrixServerAction(
                    minecraft, G6MatrixServerAction.CLEAR, frame, snapshot
            );
        }

        int streamEndFrame = config.streamStartFrame()
                + (config.streamOffsets().length - 1) * config.streamStepFrames();
        if (frame >= config.streamStartFrame() && frame <= streamEndFrame
                && (frame - config.streamStartFrame()) % config.streamStepFrames() == 0) {
            int index = (frame - config.streamStartFrame()) / config.streamStepFrames();
            if (index == 0) {
                this.g6MatrixStreamIndex = -1;
            }
            GiLiveRuntime.FinalSnapshot snapshot = index == 0
                    ? requireCleanG6MatrixSnapshot(
                    minecraft, g6MatrixStreamRecoveryName(index))
                    : requireNearReadyG6MatrixSnapshot(
                    minecraft, g6MatrixStreamRecoveryName(index));
            if (snapshot == null) return;
            this.g6MatrixStreamIndex = index;
            this.g6MatrixStreamTargetOffset = config.streamOffsets()[index];
            this.g6MatrixStreamTargetYOffset = config.streamYOffsets()[index];
            requestG6MatrixServerAction(
                    minecraft, G6MatrixServerAction.STREAM, frame, snapshot
            );
        } else if (frame == config.teleportFrame()) {
            // STEP_7's exact-near receipt must already be closed, but unfinished compatible
            // mid/far scroll work is deliberately allowed here: the production coordinator
            // must defer and merge this more severe FULL_RESET instead of exposing stale GI.
            GiLiveRuntime.FinalSnapshot snapshot = requireNearReadyG6MatrixSnapshot(
                    minecraft, "TELEPORT_OUT"
            );
            if (snapshot == null) return;
            requestG6MatrixServerAction(
                    minecraft, G6MatrixServerAction.TELEPORT, frame, snapshot
            );
        } else if (frame == config.teleportReturnFrame()) {
            GiLiveRuntime.FinalSnapshot snapshot = requireCleanG6MatrixSnapshot(
                    minecraft, "TELEPORT_RETURN"
            );
            if (snapshot == null) return;
            requestG6MatrixServerAction(
                    minecraft, G6MatrixServerAction.TELEPORT_RETURN, frame, snapshot
            );
        } else if (frame == config.netherEnterFrame()) {
            GiLiveRuntime.FinalSnapshot snapshot = requireCleanG6MatrixSnapshot(
                    minecraft, "NETHER_ENTER"
            );
            if (snapshot == null) return;
            requestG6MatrixServerAction(
                    minecraft, G6MatrixServerAction.NETHER_ENTER, frame, snapshot
            );
        } else if (frame >= config.netherReturnFrame()
                && (this.g6MatrixReceiptMask & G6_MATRIX_RECEIPT_NETHER) == 0
                && this.g6MatrixAwaitingClientAction == null
                && this.g6MatrixAwaitingRecovery == null) {
            int requestedFrame = config.netherReturnFrame();
            if (g6MatrixPreActionCleanWaitExpired(frame, requestedFrame)) {
                logG6MatrixPendingRecovery(minecraft, "NETHER_RETURN");
                fail(minecraft, "G6 matrix action NETHER_RETURN exceeded its bounded "
                        + "full-field pre-action wait");
                return;
            }
            GiLiveRuntime.FinalSnapshot snapshot = cleanG6MatrixSnapshotOrNull();
            if (snapshot == null) {
                if (frame == requestedFrame) {
                    Metallum.LOGGER.info(
                            "METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_PRE_ACTION_WAIT route={} "
                                    + "action=NETHER_RETURN requested_frame={} deadline={} "
                                    + "status=WAITING",
                            this.route.routeId(), requestedFrame,
                            requestedFrame + G6_MATRIX_PRE_ACTION_CLEAN_TIMEOUT_FRAMES
                    );
                }
                return;
            }
            if (frame > requestedFrame) {
                Metallum.LOGGER.info(
                        "METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_PRE_ACTION_WAIT route={} "
                                + "action=NETHER_RETURN requested_frame={} measured_frame={} "
                                + "waited_frames={} ready_mask={} build_in_flight={} status=PASS",
                        this.route.routeId(), requestedFrame, frame, frame - requestedFrame,
                        snapshot.readyMask(), snapshot.buildInFlight()
                );
            }
            requestG6MatrixServerAction(
                    minecraft, G6MatrixServerAction.NETHER_RETURN, requestedFrame, snapshot
            );
        }
    }

    private GiLiveRuntime.FinalSnapshot requireCleanG6MatrixSnapshot(
            final Minecraft minecraft, final String action
    ) {
        GiLiveRuntime.FinalSnapshot snapshot = cleanG6MatrixSnapshotOrNull();
        if (snapshot == null) {
            logG6MatrixPendingRecovery(minecraft, action);
            fail(minecraft, "G6 matrix action " + action + " lacks a clean current field");
        }
        return snapshot;
    }

    private GiLiveRuntime.FinalSnapshot cleanG6MatrixSnapshotOrNull() {
        if (this.g6MatrixServerTaskPending.get()
                || this.g6MatrixAwaitingClientAction != null
                || this.g6MatrixAwaitingRecovery != null
                || (this.g6MatrixResourceReload != null
                && !this.g6MatrixResourceReload.isDone())) {
            return null;
        }
        GiLiveRuntime.FinalSnapshot snapshot = GiLiveRuntime.finalSnapshot();
        if (GiLiveRuntime.admissionState() != GiLiveRuntime.AdmissionState.READY
                || !GiLiveRuntime.finalReceiptIsCurrent(snapshot, GiLiveRuntime.deviceGeneration())
                || snapshot.readyMask() != 7 || snapshot.buildInFlight()
                || snapshot.staleRejects() != 0L || snapshot.rejectedCount() != 0L) {
            return null;
        }
        return snapshot;
    }

    static boolean g6MatrixPreActionCleanWaitExpired(
            final int measuredFrame, final int requestedFrame
    ) {
        return measuredFrame > (long) requestedFrame
                + G6_MATRIX_PRE_ACTION_CLEAN_TIMEOUT_FRAMES;
    }

    /** Rapid stream steps may supersede compatible mid/far work after exact near recovery. */
    private GiLiveRuntime.FinalSnapshot requireNearReadyG6MatrixSnapshot(
            final Minecraft minecraft, final String action
    ) {
        if (this.g6MatrixServerTaskPending.get()
                || this.g6MatrixAwaitingClientAction != null
                || this.g6MatrixAwaitingRecovery != null
                || (this.g6MatrixResourceReload != null
                && !this.g6MatrixResourceReload.isDone())) {
            logG6MatrixPendingRecovery(minecraft, action);
            fail(minecraft, "G6 matrix action " + action + " overlapped near recovery");
            return null;
        }
        GiLiveRuntime.FinalSnapshot snapshot = GiLiveRuntime.finalSnapshot();
        if (GiLiveRuntime.admissionState() != GiLiveRuntime.AdmissionState.READY
                || !GiLiveRuntime.finalReceiptIsCurrent(
                snapshot, GiLiveRuntime.deviceGeneration())
                || !g6MatrixRecoveryCoverageReady(
                snapshot.readyMask(), snapshot.buildInFlight(), true)
                || snapshot.staleRejects() != 0L || snapshot.rejectedCount() != 0L) {
            logG6MatrixPendingRecovery(minecraft, action);
            fail(minecraft, "G6 matrix action " + action
                    + " lacks current exact near coverage");
            return null;
        }
        return snapshot;
    }

    private void logG6MatrixPendingRecovery(
            final Minecraft minecraft, final String nextAction
    ) {
        GiLiveRuntime.FinalSnapshot snapshot = GiLiveRuntime.finalSnapshot();
        long sampleAfter = g6MatrixLatencySamples(
                snapshot, this.g6MatrixRecoveryLatencyClass
        );
        Metallum.LOGGER.error(
                "METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_PENDING next_action={} "
                        + "measured_frame={} server_task_pending={} awaiting_client={} "
                        + "awaiting_recovery={} resource_reload_pending={} terrain_queue_empty={} "
                        + "deadline={} admission={} final_current={} device_generation={} "
                        + "receipt_device={} ready_mask={} build_in_flight={} stale={} rejected={} "
                        + "field_generation={} source_tick={} latency_class={} sample_before={} "
                        + "sample_after={} terrain_required={} terrain_submit_before={} "
                        + "terrain_submit_after={} terrain_device_before={} terrain_device_after={} "
                        + "terrain_field_before={} terrain_field_after={} terrain_source_before={} "
                        + "terrain_source_after={} bind_status={} carrier_safe={} "
                        + "frame_compatible={} exact_mask_nonzero={}",
                nextAction, this.measuredFrames, this.g6MatrixServerTaskPending.get(),
                this.g6MatrixAwaitingClientAction, this.g6MatrixAwaitingRecovery,
                this.g6MatrixResourceReload != null && !this.g6MatrixResourceReload.isDone(),
                minecraft.levelRenderer.hasRenderedAllSections(), this.g6MatrixRecoveryDeadline,
                GiLiveRuntime.admissionState(),
                GiLiveRuntime.finalReceiptIsCurrent(snapshot, GiLiveRuntime.deviceGeneration()),
                GiLiveRuntime.deviceGeneration(), snapshot.deviceGeneration(), snapshot.readyMask(),
                snapshot.buildInFlight(), snapshot.staleRejects(), snapshot.rejectedCount(),
                snapshot.fieldGeneration(), snapshot.sourceTick(),
                g6MatrixLatencyClassName(this.g6MatrixRecoveryLatencyClass),
                this.g6MatrixRecoverySampleCount, sampleAfter,
                this.g6MatrixRecoveryRequiresTerrainBinding,
                this.g6MatrixRecoveryTerrainSubmit, snapshot.latestTerrainSubmitIndex(),
                this.g6MatrixRecoveryTerrainDeviceGeneration,
                snapshot.latestTerrainDeviceGeneration(),
                this.g6MatrixRecoveryTerrainFieldGeneration,
                snapshot.latestTerrainFieldGeneration(),
                this.g6MatrixRecoveryTerrainSourceTick,
                snapshot.latestTerrainSourceTick(), snapshot.latestTerrainBindStatus(),
                snapshot.latestTerrainCarrierSafe(), snapshot.latestTerrainFrameCompatible(),
                snapshot.latestTerrainExactMaskNonzero()
        );
        Metallum.LOGGER.error(
                "METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_PENDING_STATE {}",
                MetalDevice.getInstance().giLiveDebugSummary()
        );
    }

    private void requestG6MatrixServerAction(
            final Minecraft minecraft,
            final G6MatrixServerAction action,
            final int requestedFrame,
            final GiLiveRuntime.FinalSnapshot baseline
    ) {
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null || this.g6MatrixAwaitingClientAction != null
                || !this.g6MatrixServerTaskPending.compareAndSet(false, true)) {
            fail(minecraft, "G6 matrix could not serialize server action " + action);
            return;
        }
        this.g6MatrixAwaitingClientAction = action;
        this.g6MatrixActiveRequestedFrame = requestedFrame;
        this.g6MatrixCompletedServerAction = null;
        beginG6MatrixRecovery(
                g6MatrixRecoveryName(action), requestedFrame, baseline,
                g6MatrixLatencyClass(action), g6MatrixReceiptBit(action), false,
                g6MatrixAllCascadeStabilizationTimeoutFrames(
                        action == G6MatrixServerAction.TELEPORT,
                        action == G6MatrixServerAction.NETHER_ENTER
                                || action == G6MatrixServerAction.NETHER_RETURN
                )
        );
        try {
            server.execute(() -> {
                try {
                    this.g6MatrixServerFailure = applyG6MatrixServerAction(server, action);
                    this.g6MatrixCompletedServerAction = action;
                } catch (RuntimeException exception) {
                    this.g6MatrixServerFailure = "G6 matrix server action " + action
                            + " failed: " + exception.getClass().getSimpleName();
                    Metallum.LOGGER.error("G6 matrix server action failed: " + action, exception);
                } finally {
                    this.g6MatrixServerTaskPending.set(false);
                }
            });
        } catch (RuntimeException exception) {
            this.g6MatrixServerTaskPending.set(false);
            this.g6MatrixAwaitingClientAction = null;
            fail(minecraft, "G6 matrix could not submit server action " + action);
        }
    }

    private String applyG6MatrixServerAction(
            final IntegratedServer server, final G6MatrixServerAction action
    ) {
        G6MatrixConfig config = this.route.g6Matrix();
        ServerPlayer player = server.getPlayerList().getPlayer(this.route.playerUuid());
        ServerLevel overworld = server.getLevel(this.route.dimension());
        if (config == null || player == null || overworld == null) {
            return "G6 matrix server state is unavailable";
        }
        switch (action) {
            case LAVA_APPLY -> {
                if (!overworld.getBlockState(config.lavaPosition()).is(Blocks.AIR)
                        || !overworld.setBlock(
                        config.lavaPosition(), Blocks.LAVA.defaultBlockState(), Block.UPDATE_ALL
                )) return "G6 matrix lava placement was rejected";
            }
            case LAVA_REMOVE -> {
                if (!overworld.getBlockState(config.lavaPosition()).is(Blocks.LAVA)
                        || !overworld.setBlock(
                        config.lavaPosition(), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL
                )) return "G6 matrix lava removal was rejected";
            }
            case DAY -> setG6MatrixClock(server, overworld, config.dayTicks());
            case NIGHT -> setG6MatrixClock(server, overworld, config.nightTicks());
            case RAIN -> setG6MatrixWeather(server, overworld, true);
            // Keep each exact-attribution matrix event to one physical source mutation.
            // DAY/NIGHT cover the clock; NETHER_RETURN restores the canonical route clock.
            case CLEAR -> setG6MatrixWeather(server, overworld, false);
            case STREAM -> {
                String failure = teleportG6MatrixPlayer(
                        server, player, overworld,
                        this.route.x() + this.g6MatrixStreamTargetOffset,
                        this.route.y() + this.g6MatrixStreamTargetYOffset,
                        this.route.z(), this.route.yaw(), this.route.pitch(), true
                );
                if (failure != null) return failure;
            }
            case TELEPORT -> {
                String failure = teleportG6MatrixPlayer(
                        server, player, overworld,
                        this.route.x() + config.teleportOffsetX(),
                        this.route.y() + config.teleportOffsetY(),
                        this.route.z() + config.teleportOffsetZ(),
                        this.route.yaw(), this.route.pitch(), true
                );
                if (failure != null) return failure;
            }
            case TELEPORT_RETURN -> {
                String failure = teleportG6MatrixPlayer(
                        server, player, overworld,
                        this.route.x(), this.route.y(), this.route.z(),
                        this.route.yaw(), this.route.pitch(), true
                );
                if (failure != null) return failure;
            }
            case NETHER_ENTER -> {
                ServerLevel nether = server.getLevel(Level.NETHER);
                if (nether == null) return "G6 matrix Nether dimension is unavailable";
                if (!this.g6MatrixNetherPrepared
                        || nether.getChunkSource().getChunkNow(
                        this.g6MatrixNetherChunkX, this.g6MatrixNetherChunkZ
                ) == null) {
                    return "G6 matrix Nether target chunk is not prepared and current";
                }
                String failure = teleportG6MatrixPlayer(
                        server, player, nether,
                        config.netherX(), config.netherY(), config.netherZ(),
                        0.0F, 15.0F, false
                );
                if (failure != null) return failure;
            }
            case NETHER_RETURN -> {
                setG6MatrixWeather(server, overworld, false);
                setG6MatrixClock(server, overworld, this.route.clockTicks());
                String failure = teleportG6MatrixPlayer(
                        server, player, overworld,
                        this.route.x(), this.route.y(), this.route.z(),
                        this.route.yaw(), this.route.pitch(), true
                );
                if (failure != null) return failure;
                releaseG6MatrixNetherChunk(server);
            }
        }
        return null;
    }

    private void setG6MatrixClock(
            final IntegratedServer server, final ServerLevel level, final long ticks
    ) {
        Holder<WorldClock> clock = level.dimensionType().defaultClock().orElse(null);
        if (clock == null) throw new IllegalStateException("G6 matrix clock is unavailable");
        server.clockManager().setTotalTicks(clock, ticks);
        server.clockManager().setPaused(clock, true);
    }

    private static void setG6MatrixWeather(
            final IntegratedServer server, final ServerLevel level, final boolean rain
    ) {
        server.setWeatherParameters(rain ? 0 : 6000, rain ? 6000 : 0, rain, false);
        level.setRainLevel(rain ? 1.0F : 0.0F);
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.execute(() -> {
            if (minecraft.level != null
                    && minecraft.level.dimension().equals(level.dimension())) {
                minecraft.level.setRainLevel(rain ? 1.0F : 0.0F);
            }
        });
    }

    private static String teleportG6MatrixPlayer(
            final IntegratedServer server,
            final ServerPlayer player,
            final ServerLevel target,
            final double x,
            final double y,
            final double z,
            final float yaw,
            final float pitch,
            final boolean allowChunkLoad
    ) {
        int chunkX = Mth.floor(x) >> 4;
        int chunkZ = Mth.floor(z) >> 4;
        if (allowChunkLoad) {
            target.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, true);
        } else if (target.getChunkSource().getChunkNow(chunkX, chunkZ) == null) {
            return "G6 matrix server teleport target chunk is not already loaded";
        }
        boolean frozen = server.tickRateManager().isFrozen();
        try {
            if (!player.level().dimension().equals(target.dimension()) && frozen) {
                server.tickRateManager().setFrozen(false);
            }
            boolean teleported = player.teleportTo(
                    target, x, y, z, Set.<Relative>of(), yaw, pitch, true
            );
            player.setDeltaMovement(0.0, 0.0, 0.0);
            return teleported ? null : "G6 matrix server teleport was rejected";
        } finally {
            server.tickRateManager().setFrozen(frozen);
        }
    }

    private void releaseG6MatrixNetherChunk(final IntegratedServer server) {
        if (!this.g6MatrixNetherChunkForcedByBenchmark) return;
        ServerLevel nether = server.getLevel(Level.NETHER);
        if (nether == null || !nether.setChunkForced(
                this.g6MatrixNetherChunkX, this.g6MatrixNetherChunkZ, false
        )) {
            throw new IllegalStateException("G6 matrix Nether target chunk could not be unforced");
        }
        this.g6MatrixNetherChunkForcedByBenchmark = false;
    }

    private void restoreG6MatrixNetherPreparation(final Minecraft minecraft) {
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null) return;
        server.executeBlocking(() -> releaseG6MatrixNetherChunk(server));
    }

    private void pollG6MatrixServerAction(final Minecraft minecraft) {
        G6MatrixServerAction action = this.g6MatrixAwaitingClientAction;
        if (action == null || this.g6MatrixServerTaskPending.get()
                || this.g6MatrixCompletedServerAction != action) return;
        if (this.g6MatrixServerFailure != null) {
            fail(minecraft, this.g6MatrixServerFailure);
            return;
        }
        if (!g6MatrixClientActionIsVisible(minecraft, action)) return;
        if (action == G6MatrixServerAction.NETHER_RETURN
                && !restoreG6MatrixSourcesAfterDimension(minecraft)) return;
        logG6MatrixServerAction(action);
        if (this.g6MatrixRecoveryLatencyClass == G6_MATRIX_LOCAL_ENVIRONMENT) {
            // The server clock and weather are now visible on the client. Only a
            // subsequent terrain draw can prove that GI survived the transition.
            captureG6MatrixTerrainBinding(GiLiveRuntime.finalSnapshot());
        }
        this.g6MatrixAwaitingClientAction = null;
        this.g6MatrixCompletedServerAction = null;
        this.g6MatrixRecoveryActionVisible = true;
    }

    private boolean g6MatrixClientActionIsVisible(
            final Minecraft minecraft, final G6MatrixServerAction action
    ) {
        G6MatrixConfig config = this.route.g6Matrix();
        if (config == null || minecraft.player == null || minecraft.level == null) return false;
        return switch (action) {
            case LAVA_APPLY -> minecraft.level.dimension().equals(this.route.dimension())
                    && minecraft.level.getBlockState(config.lavaPosition()).is(Blocks.LAVA);
            case LAVA_REMOVE -> minecraft.level.dimension().equals(this.route.dimension())
                    && minecraft.level.getBlockState(config.lavaPosition()).is(Blocks.AIR);
            case DAY -> minecraft.level.dimension().equals(this.route.dimension())
                    && minecraft.level.getDefaultClockTime() == config.dayTicks();
            case NIGHT -> minecraft.level.dimension().equals(this.route.dimension())
                    && minecraft.level.getDefaultClockTime() == config.nightTicks();
            case RAIN -> minecraft.level.dimension().equals(this.route.dimension())
                    && minecraft.level.isRaining();
            case CLEAR -> g6MatrixClearVisible(
                    minecraft.level.dimension().equals(this.route.dimension()),
                    minecraft.level.getRainLevel(1.0F)
            );
            case STREAM -> sameG6MatrixPosition(
                    minecraft.player,
                    this.route.x() + this.g6MatrixStreamTargetOffset,
                    this.route.y() + this.g6MatrixStreamTargetYOffset, this.route.z()
            );
            case TELEPORT -> sameG6MatrixPosition(
                    minecraft.player,
                    this.route.x() + config.teleportOffsetX(),
                    this.route.y() + config.teleportOffsetY(),
                    this.route.z() + config.teleportOffsetZ()
            );
            case TELEPORT_RETURN -> minecraft.level.dimension().equals(this.route.dimension())
                    && sameG6MatrixPosition(
                    minecraft.player, this.route.x(), this.route.y(), this.route.z()
            );
            case NETHER_ENTER -> minecraft.level.dimension().equals(Level.NETHER)
                    && sameG6MatrixPosition(
                    minecraft.player, config.netherX(), config.netherY(), config.netherZ()
            );
            case NETHER_RETURN -> minecraft.level.dimension().equals(this.route.dimension())
                    && sameG6MatrixPosition(
                    minecraft.player, this.route.x(), this.route.y(), this.route.z()
            );
        };
    }

    private boolean sameG6MatrixPosition(
            final Entity entity, final double x, final double y, final double z
    ) {
        return Math.abs(entity.getX() - x) <= this.route.positionEpsilon()
                && Math.abs(entity.getY() - y) <= this.route.positionEpsilon()
                && Math.abs(entity.getZ() - z) <= this.route.positionEpsilon();
    }

    static boolean g6MatrixClearVisible(
            final boolean inRouteDimension, final float rainLevel
    ) {
        return inRouteDimension && rainLevel == 0.0F;
    }

    private void logG6MatrixServerAction(final G6MatrixServerAction action) {
        String marker = switch (action) {
            case LAVA_APPLY -> "LAVA_APPLIED";
            case LAVA_REMOVE -> "LAVA_REMOVED";
            case DAY -> "DAY";
            case NIGHT -> "NIGHT";
            case RAIN -> "RAIN";
            case CLEAR -> "CLEAR";
            case STREAM -> "STREAM_STEP";
            case TELEPORT -> "TELEPORT_OUT";
            case TELEPORT_RETURN -> "TELEPORT_RETURN";
            case NETHER_ENTER -> "NETHER_ENTER";
            case NETHER_RETURN -> "OVERWORLD_RETURN";
        };
        if (action == G6MatrixServerAction.STREAM) {
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_EVENT route={} action={} "
                            + "requested_frame={} measured_frame={} index={} offset={} "
                            + "y_offset={} status=PASS",
                    this.route.routeId(), marker, this.g6MatrixActiveRequestedFrame,
                    this.measuredFrames, this.g6MatrixStreamIndex,
                    this.g6MatrixStreamTargetOffset, this.g6MatrixStreamTargetYOffset
            );
        } else {
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_EVENT route={} action={} "
                            + "requested_frame={} measured_frame={} status=PASS",
                    this.route.routeId(), marker, this.g6MatrixActiveRequestedFrame,
                    this.measuredFrames
            );
        }
    }

    private void pollG6MatrixResourceReload(final Minecraft minecraft) {
        CompletableFuture<Void> reload = this.g6MatrixResourceReload;
        if (reload == null || !reload.isDone() || this.g6ReloadAwaitingGeneration >= 0L) return;
        try {
            reload.join();
        } catch (RuntimeException exception) {
            fail(minecraft, "G6 matrix resource reload failed: "
                    + exception.getClass().getSimpleName());
            return;
        }
        this.g6MatrixResourceReload = null;
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_EVENT route={} "
                        + "action=RESOURCE_RELOAD requested_frame={} measured_frame={} status=PASS",
                this.route.routeId(), this.route.g6Matrix().resourceReloadFrame(),
                this.measuredFrames
        );
        this.g6MatrixRecoveryActionVisible = true;
    }

    private void beginG6MatrixRecovery(
            final String action,
            final int requestedFrame,
            final GiLiveRuntime.FinalSnapshot baseline,
            final int latencyClass,
            final int receiptBit,
            final boolean actionVisible
    ) {
        beginG6MatrixRecovery(
                action, requestedFrame, baseline, latencyClass, receiptBit, actionVisible,
                G6_MATRIX_RECOVERY_TIMEOUT_FRAMES
        );
    }

    private void beginG6MatrixRecovery(
            final String action,
            final int requestedFrame,
            final GiLiveRuntime.FinalSnapshot baseline,
            final int latencyClass,
            final int receiptBit,
            final boolean actionVisible,
            final int stabilizationTimeoutFrames
    ) {
        if (this.g6MatrixAwaitingRecovery != null || stabilizationTimeoutFrames <= 0) {
            throw new IllegalStateException("G6 matrix recovery windows overlapped");
        }
        this.g6MatrixAwaitingRecovery = action;
        this.g6MatrixRecoveryRequestedFrame = requestedFrame;
        this.g6MatrixRecoveryFieldGeneration = baseline.fieldGeneration();
        this.g6MatrixRecoverySampleCount = g6MatrixLatencySamples(baseline, latencyClass);
        this.g6MatrixRecoveryLatencyClass = latencyClass;
        this.g6MatrixRecoveryActionVisible = actionVisible;
        this.g6MatrixRecoveryRequiresTerrainBinding = false;
        this.g6MatrixRecoveryReceiptBit = receiptBit;
        this.g6MatrixRecoveryDeadline = Math.addExact(
                requestedFrame, stabilizationTimeoutFrames
        );
    }

    private void beginG6MatrixTerrainRecovery(
            final String action,
            final int requestedFrame,
            final GiLiveRuntime.FinalSnapshot baseline,
            final int receiptBit
    ) {
        beginG6MatrixRecovery(
                action, requestedFrame, baseline, G6_MATRIX_LATENCY_NONE, receiptBit, true
        );
        captureG6MatrixTerrainRecoveryBaseline(baseline);
    }

    private void captureG6MatrixTerrainRecoveryBaseline(
            final GiLiveRuntime.FinalSnapshot baseline
    ) {
        captureG6MatrixTerrainBinding(baseline);
        this.g6MatrixRecoveryDeadline = Math.addExact(
                this.g6MatrixRecoveryRequestedFrame,
                G6_MATRIX_TERRAIN_RECOVERY_TIMEOUT_FRAMES
        );
    }

    private void captureG6MatrixTerrainBinding(final GiLiveRuntime.FinalSnapshot baseline) {
        this.g6MatrixRecoveryRequiresTerrainBinding = true;
        this.g6MatrixRecoveryTerrainSubmit = baseline.latestTerrainSubmitIndex();
        this.g6MatrixRecoveryTerrainDeviceGeneration =
                baseline.latestTerrainDeviceGeneration();
        this.g6MatrixRecoveryTerrainFieldGeneration = baseline.latestTerrainFieldGeneration();
        this.g6MatrixRecoveryTerrainSourceTick = baseline.latestTerrainSourceTick();
    }

    private String g6MatrixRecoveryName(final G6MatrixServerAction action) {
        return switch (action) {
            case LAVA_APPLY -> "LAVA_APPLY";
            case LAVA_REMOVE -> "LAVA_REMOVE";
            case DAY -> "DAY";
            case NIGHT -> "NIGHT";
            case RAIN -> "RAIN";
            case CLEAR -> "CLEAR";
            case STREAM -> g6MatrixStreamRecoveryName(this.g6MatrixStreamIndex);
            case TELEPORT -> "TELEPORT_OUT";
            case TELEPORT_RETURN -> "TELEPORT_RETURN";
            case NETHER_ENTER -> "NETHER_ENTER";
            case NETHER_RETURN -> "NETHER_RETURN";
        };
    }

    private static String g6MatrixStreamRecoveryName(final int index) {
        return switch (index) {
            case 0 -> "STREAM_STEP_0";
            case 1 -> "STREAM_STEP_1";
            case 2 -> "STREAM_STEP_2";
            case 3 -> "STREAM_STEP_3";
            case 4 -> "STREAM_STEP_4";
            case 5 -> "STREAM_STEP_5";
            case 6 -> "STREAM_STEP_6";
            case 7 -> "STREAM_STEP_7";
            default -> throw new IllegalArgumentException("G6 matrix stream index is invalid");
        };
    }

    private static int g6MatrixLatencyClass(final G6MatrixServerAction action) {
        return switch (action) {
            // Lava mutates both semantic occupancy and the static-emitter registry. G6 merges
            // simultaneous content/source invalidation to the source class, so the matrix must
            // predeclare that exact attribution instead of waiting on a BLOCK sample that cannot
            // honestly describe this mutation.
            case LAVA_APPLY, LAVA_REMOVE -> G6_MATRIX_LATENCY_STATIC_SOURCE;
            // Only the sky-enabled source model injects time and weather into every brick.
            case DAY, NIGHT, RAIN, CLEAR -> GiEnvironmentSource.localEmittersOnlyRequested()
                    ? G6_MATRIX_LOCAL_ENVIRONMENT : G6_MATRIX_LATENCY_FULL_RESET;
            case STREAM -> G6_MATRIX_LATENCY_SCROLL;
            case TELEPORT, TELEPORT_RETURN, NETHER_ENTER, NETHER_RETURN ->
                    G6_MATRIX_LATENCY_FULL_RESET;
        };
    }

    private int g6MatrixReceiptBit(final G6MatrixServerAction action) {
        return switch (action) {
            case LAVA_REMOVE -> G6_MATRIX_RECEIPT_LAVA;
            case NIGHT -> G6_MATRIX_RECEIPT_DAY_NIGHT;
            case CLEAR -> G6_MATRIX_RECEIPT_RAIN;
            case STREAM -> this.g6MatrixStreamIndex
                    == this.route.g6Matrix().streamOffsets().length - 1
                    ? G6_MATRIX_RECEIPT_STREAM : 0;
            case TELEPORT_RETURN -> G6_MATRIX_RECEIPT_TELEPORT;
            case NETHER_RETURN -> G6_MATRIX_RECEIPT_NETHER;
            default -> 0;
        };
    }

    private static long g6MatrixLatencySamples(
            final GiLiveRuntime.FinalSnapshot snapshot, final int latencyClass
    ) {
        return switch (latencyClass) {
            case G6_MATRIX_LATENCY_BLOCK -> snapshot.blockSamples();
            case G6_MATRIX_LATENCY_STATIC_SOURCE -> snapshot.staticSourceSamples();
            case G6_MATRIX_LATENCY_SCROLL -> snapshot.scrollSamples();
            case G6_MATRIX_LATENCY_FULL_RESET, G6_MATRIX_LOCAL_ENVIRONMENT -> snapshot.fullResetSamples();
            default -> -1L;
        };
    }

    private static String g6MatrixLatencyClassName(final int latencyClass) {
        return switch (latencyClass) {
            case G6_MATRIX_LATENCY_BLOCK -> "BLOCK";
            case G6_MATRIX_LATENCY_STATIC_SOURCE -> "STATIC_SOURCE";
            case G6_MATRIX_LATENCY_SCROLL -> "SCROLL";
            case G6_MATRIX_LATENCY_FULL_RESET -> "FULL_RESET";
            case G6_MATRIX_LOCAL_ENVIRONMENT -> "LOCAL_ENVIRONMENT";
            default -> "NONE";
        };
    }

    static boolean g6MatrixMutationRecovered(
            final long baselineGeneration,
            final long currentGeneration,
            final long sampleBefore,
            final long sampleAfter
    ) {
        return baselineGeneration >= 0L && currentGeneration > baselineGeneration
                && sampleBefore >= 0L && sampleAfter == sampleBefore + 1L;
    }

    static boolean g6MatrixLocalEnvironmentStable(
            long baselineGeneration, long currentGeneration, long resetBefore, long resetAfter
    ) {
        // Unrelated source metadata may advance the field. A new global
        // rebuild, lost generation or missing receipt is a regression here.
        return baselineGeneration > 0L && currentGeneration >= baselineGeneration
                && resetBefore >= 0L && resetBefore == resetAfter;
    }

    static boolean g6MatrixOrbitStable(
            final long baselineGeneration,
            final long currentGeneration,
            final long blockBefore,
            final long blockAfter,
            final long staticSourceBefore,
            final long staticSourceAfter,
            final long scrollBefore,
            final long scrollAfter,
            final long fullResetBefore,
            final long fullResetAfter
    ) {
        return baselineGeneration >= 0L && currentGeneration == baselineGeneration
                && blockBefore >= 0L && blockAfter == blockBefore
                && staticSourceBefore >= 0L && staticSourceAfter == staticSourceBefore
                && scrollBefore >= 0L && scrollAfter == scrollBefore
                && fullResetBefore >= 0L && fullResetAfter == fullResetBefore;
    }

    static boolean g6MatrixTerrainReloadRecovered(
            final long submitBefore,
            final long deviceBefore,
            final long submitAfter,
            final long deviceAfter,
            final long currentDevice,
            final int bindStatus,
            final boolean carrierSafe,
            final boolean frameCompatible,
            final boolean exactMaskNonzero
    ) {
        return submitBefore >= 0L && submitAfter > submitBefore
                && deviceBefore > 0L && deviceAfter == deviceBefore
                && deviceAfter == currentDevice && bindStatus == 1
                && carrierSafe && frameCompatible && exactMaskNonzero;
    }

    static boolean g6MatrixRecoveryWindowsSufficient(
            final long chunkReloadFrame,
            final long resourceReloadFrame,
            final long dayFrame,
            final long nightFrame,
            final long rainFrame,
            final long clearFrame,
            final long streamStartFrame,
            final long teleportFrame,
            final long teleportReturnFrame,
            final long netherEnterFrame,
            final long netherReturnFrame,
            final long measureFrames
    ) {
        return resourceReloadFrame - chunkReloadFrame
                >= G6_MATRIX_RELOAD_RECOVERY_GAP_FRAMES
                && dayFrame - resourceReloadFrame
                >= G6_MATRIX_RELOAD_RECOVERY_GAP_FRAMES
                && nightFrame - dayFrame >= G6_MATRIX_STATIC_RECOVERY_GAP_FRAMES
                && rainFrame - nightFrame >= G6_MATRIX_STATIC_RECOVERY_GAP_FRAMES
                && clearFrame - rainFrame >= G6_MATRIX_STATIC_RECOVERY_GAP_FRAMES
                && streamStartFrame - clearFrame >= G6_MATRIX_STATIC_RECOVERY_GAP_FRAMES
                && teleportReturnFrame - teleportFrame
                >= G6_MATRIX_TELEPORT_RECOVERY_GAP_FRAMES
                && netherEnterFrame - teleportReturnFrame
                >= G6_MATRIX_RESET_RECOVERY_GAP_FRAMES
                && netherReturnFrame - netherEnterFrame
                >= G6_MATRIX_DIMENSION_RECOVERY_GAP_FRAMES
                && measureFrames - netherReturnFrame
                >= G6_MATRIX_DIMENSION_RECOVERY_GAP_FRAMES;
    }

    static int g6MatrixAllCascadeStabilizationTimeoutFrames(
            final boolean teleportOut,
            final boolean dimensionChange
    ) {
        if (teleportOut) return G6_MATRIX_TELEPORT_STABILIZATION_TIMEOUT_FRAMES;
        return dimensionChange ? G6_MATRIX_DIMENSION_STABILIZATION_TIMEOUT_FRAMES
                : G6_MATRIX_RECOVERY_TIMEOUT_FRAMES;
    }

    static boolean g6MatrixScrollWindowsSufficient(
            final long streamStartFrame,
            final long streamStepFrames,
            final int streamStepCount,
            final long teleportFrame
    ) {
        if (streamStartFrame < 0L || streamStepCount != 8
                || streamStepFrames < G6_MATRIX_SCROLL_STEP_MIN_FRAMES
                || streamStepFrames > G6_MATRIX_SCROLL_STEP_MAX_FRAMES) return false;
        long streamEndFrame = Math.addExact(
                streamStartFrame, Math.multiplyExact(streamStepFrames, streamStepCount - 1L)
        );
        return teleportFrame - streamEndFrame
                >= G6_MATRIX_SCROLL_FINAL_RECOVERY_GAP_FRAMES;
    }

    static boolean g6MatrixRecoveryCoverageReady(
            final int readyMask,
            final boolean buildInFlight,
            final boolean nearScrollRecovery
    ) {
        return nearScrollRecovery ? (readyMask & 1) != 0
                : readyMask == 7 && !buildInFlight;
    }

    static boolean g6MatrixTerrainQueueGateSatisfied(
            final boolean requiresTerrainBinding,
            final boolean terrainQueueEmpty
    ) {
        return !requiresTerrainBinding || terrainQueueEmpty;
    }

    private void pollG6MatrixRecovery(final Minecraft minecraft) {
        if (!this.g6MatrixRecoveryActionVisible) return;
        if (this.measuredFrames > this.g6MatrixRecoveryDeadline) {
            logG6MatrixPendingRecovery(minecraft, "RECOVERY_TIMEOUT");
            fail(minecraft, "G6 matrix recovery timed out for " + this.g6MatrixAwaitingRecovery);
            return;
        }
        if (minecraft.level == null || !g6MatrixTerrainQueueGateSatisfied(
                this.g6MatrixRecoveryRequiresTerrainBinding,
                minecraft.levelRenderer.hasRenderedAllSections()
        )) return;
        GiLiveRuntime.FinalSnapshot snapshot = GiLiveRuntime.finalSnapshot();
        boolean nearScrollRecovery = this.g6MatrixRecoveryLatencyClass
                == G6_MATRIX_LATENCY_SCROLL;
        if (GiLiveRuntime.admissionState() != GiLiveRuntime.AdmissionState.READY
                || !GiLiveRuntime.finalReceiptIsCurrent(snapshot, GiLiveRuntime.deviceGeneration())
                || !g6MatrixRecoveryCoverageReady(
                snapshot.readyMask(), snapshot.buildInFlight(), nearScrollRecovery)) return;
        if (snapshot.staleRejects() != 0L || snapshot.rejectedCount() != 0L) {
            fail(minecraft, "G6 matrix recovery observed stale/rejected transport");
            return;
        }
        long sampleCount = g6MatrixLatencySamples(
                snapshot, this.g6MatrixRecoveryLatencyClass
        );
        boolean trackSamples =
                this.g6MatrixRecoveryLatencyClass != G6_MATRIX_LATENCY_NONE;
        if (this.g6MatrixRecoveryLatencyClass == G6_MATRIX_LOCAL_ENVIRONMENT) {
            if (!this.g6MatrixRecoveryRequiresTerrainBinding
                    || !g6MatrixLocalEnvironmentStable(
                            this.g6MatrixRecoveryFieldGeneration, snapshot.fieldGeneration(),
                            this.g6MatrixRecoverySampleCount, sampleCount)) {
                fail(minecraft, "G6 local emitter matrix lost stable coverage after "
                        + this.g6MatrixAwaitingRecovery);
                return;
            }
        } else if (trackSamples && !g6MatrixMutationRecovered(
                this.g6MatrixRecoveryFieldGeneration, snapshot.fieldGeneration(),
                this.g6MatrixRecoverySampleCount, sampleCount
        )) return;
        if (this.g6MatrixRecoveryRequiresTerrainBinding) {
            if (!g6MatrixTerrainReloadRecovered(
                    this.g6MatrixRecoveryTerrainSubmit,
                    this.g6MatrixRecoveryTerrainDeviceGeneration,
                    snapshot.latestTerrainSubmitIndex(),
                    snapshot.latestTerrainDeviceGeneration(),
                    GiLiveRuntime.deviceGeneration(),
                    snapshot.latestTerrainBindStatus(),
                    snapshot.latestTerrainCarrierSafe(),
                    snapshot.latestTerrainFrameCompatible(),
                    snapshot.latestTerrainExactMaskNonzero()
            )) return;
            if (trackSamples) {
                Metallum.LOGGER.info(
                        "METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_RECOVERY route={} action={} "
                                + "requested_frame={} measured_frame={} baseline_generation={} "
                                + "field_generation={} latency_class={} sample_before={} "
                                + "sample_after={} terrain_submit_before={} terrain_submit_after={} "
                                + "terrain_device_before={} terrain_device_after={} current_device={} "
                                + "terrain_field_before={} terrain_field_after={} current_field={} "
                                + "terrain_source_before={} terrain_source_after={} current_source={} "
                                + "bind_status=1 carrier_safe=true frame_compatible=true "
                                + "exact_mask_nonzero=true ready_mask=7 "
                                + "build_in_flight=false status=PASS",
                        this.route.routeId(), this.g6MatrixAwaitingRecovery,
                        this.g6MatrixRecoveryRequestedFrame, this.measuredFrames,
                        this.g6MatrixRecoveryFieldGeneration, snapshot.fieldGeneration(),
                        g6MatrixLatencyClassName(this.g6MatrixRecoveryLatencyClass),
                        this.g6MatrixRecoverySampleCount, sampleCount,
                        this.g6MatrixRecoveryTerrainSubmit, snapshot.latestTerrainSubmitIndex(),
                        this.g6MatrixRecoveryTerrainDeviceGeneration,
                        snapshot.latestTerrainDeviceGeneration(), GiLiveRuntime.deviceGeneration(),
                        this.g6MatrixRecoveryTerrainFieldGeneration,
                        snapshot.latestTerrainFieldGeneration(), snapshot.fieldGeneration(),
                        this.g6MatrixRecoveryTerrainSourceTick,
                        snapshot.latestTerrainSourceTick(), snapshot.sourceTick()
                );
            } else {
                Metallum.LOGGER.info(
                        "METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_RECOVERY route={} action={} "
                                + "requested_frame={} measured_frame={} "
                                + "terrain_submit_before={} terrain_submit_after={} "
                                + "terrain_device_before={} terrain_device_after={} current_device={} "
                                + "terrain_field_before={} terrain_field_after={} current_field={} "
                                + "terrain_source_before={} terrain_source_after={} current_source={} "
                                + "bind_status=1 carrier_safe=true frame_compatible=true "
                                + "exact_mask_nonzero=true ready_mask=7 "
                                + "build_in_flight=false status=PASS",
                        this.route.routeId(), this.g6MatrixAwaitingRecovery,
                        this.g6MatrixRecoveryRequestedFrame, this.measuredFrames,
                        this.g6MatrixRecoveryTerrainSubmit, snapshot.latestTerrainSubmitIndex(),
                        this.g6MatrixRecoveryTerrainDeviceGeneration,
                        snapshot.latestTerrainDeviceGeneration(), GiLiveRuntime.deviceGeneration(),
                        this.g6MatrixRecoveryTerrainFieldGeneration,
                        snapshot.latestTerrainFieldGeneration(), snapshot.fieldGeneration(),
                        this.g6MatrixRecoveryTerrainSourceTick,
                        snapshot.latestTerrainSourceTick(), snapshot.sourceTick()
                );
            }
        } else {
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_RECOVERY route={} action={} "
                            + "requested_frame={} measured_frame={} baseline_generation={} "
                            + "field_generation={} latency_class={} sample_before={} "
                            + "sample_after={} ready_mask={} build_in_flight={} status=PASS",
                    this.route.routeId(), this.g6MatrixAwaitingRecovery,
                    this.g6MatrixRecoveryRequestedFrame, this.measuredFrames,
                    this.g6MatrixRecoveryFieldGeneration, snapshot.fieldGeneration(),
                    g6MatrixLatencyClassName(this.g6MatrixRecoveryLatencyClass),
                    this.g6MatrixRecoverySampleCount, sampleCount, snapshot.readyMask(),
                    snapshot.buildInFlight()
            );
        }
        this.g6MatrixReceiptMask |= this.g6MatrixRecoveryReceiptBit;
        this.g6MatrixAwaitingRecovery = null;
        this.g6MatrixRecoveryActionVisible = false;
        this.g6MatrixRecoveryRequiresTerrainBinding = false;
        this.g6MatrixRecoveryReceiptBit = 0;
    }

    private boolean restoreG6MatrixSourcesAfterDimension(final Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null
                || !minecraft.level.dimension().equals(this.route.dimension())) return false;
        for (ItemEntity probe : this.l6ProbeEntities) probe.discard();
        this.l6ProbeEntities.clear();
        minecraft.player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.TORCH));
        G6MatrixConfig config = this.route.g6Matrix();
        ItemEntity probe = new ItemEntity(
                minecraft.level, config.entityX(), config.entityY(), config.entityZ(),
                new ItemStack(Items.TORCH), 0.0, 0.0, 0.0
        );
        probe.setUUID(UUID.nameUUIDFromBytes(
                "metallum-g6-matrix-probe-return".getBytes(StandardCharsets.UTF_8)
        ));
        int probeId = 1_999_999_899;
        if (minecraft.level.getEntity(probeId) != null) return false;
        probe.setId(probeId);
        probe.setNoGravity(true);
        probe.setDeltaMovement(0.0, 0.0, 0.0);
        minecraft.level.addEntity(probe);
        this.l6ProbeEntities.add(probe);
        restoreG6MatrixPose(minecraft);
        return true;
    }

    private void restoreG6MatrixPose(final Minecraft minecraft) {
        if (minecraft.player == null) return;
        minecraft.player.setPos(this.route.x(), this.route.y(), this.route.z());
        minecraft.player.xOld = this.route.x();
        minecraft.player.yOld = this.route.y();
        minecraft.player.zOld = this.route.z();
        minecraft.player.setYRot(this.route.yaw());
        minecraft.player.setXRot(this.route.pitch());
        minecraft.player.yRotO = this.route.yaw();
        minecraft.player.xRotO = this.route.pitch();
        minecraft.player.setDeltaMovement(0.0, 0.0, 0.0);
    }

    record G6MatrixFinalCensus(
            long queuePending,
            long queueInFlight,
            long queueQueued,
            long queueCompleted,
            long queueDiscarded,
            boolean queueAlgebra,
            long accountedCurrent,
            long accountedStart,
            long accountedExpectedStart,
            long blockChangeSamples,
            long blockChangeP95Submits,
            long blockChangeP99Submits,
            boolean blockChangeSla,
            long staticSourceSamples,
            long staticSourceP95Submits,
            long staticSourceP99Submits,
            boolean staticSourceSla,
            long scrollSamples,
            long scrollP95Submits,
            long scrollP99Submits,
            boolean scrollSla,
            long fullResetSamples,
            long fullResetP95Submits,
            long fullResetP99Submits,
            boolean fullResetSla
    ) {
        boolean queueConverged() {
            return this.queuePending == 0L && this.queueInFlight == 0L
                    && this.queueAlgebra
                    && this.queueQueued == this.queueCompleted + this.queueDiscarded;
        }

        long accountedDelta() {
            return this.accountedCurrent - this.accountedExpectedStart;
        }

        boolean accountingStable() {
            return accountedDelta() == 0L
                    && this.accountedStart == this.accountedExpectedStart;
        }

        boolean latencyCensusComplete() {
            return this.blockChangeSamples > 0L && this.blockChangeSla
                    && this.staticSourceSamples > 0L && this.staticSourceSla
                    && this.scrollSamples > 0L && this.scrollSla
                    && this.fullResetSamples > 0L && this.fullResetSla;
        }

        boolean passed() {
            return queueConverged() && accountingStable() && latencyCensusComplete();
        }
    }

    private G6MatrixFinalCensus g6MatrixFinalCensus(
            final GiLiveRuntime.FinalSnapshot snapshot
    ) {
        return new G6MatrixFinalCensus(
                snapshot.schedulerPending(), snapshot.schedulerInFlight(),
                snapshot.schedulerQueued(), snapshot.schedulerCompleted(),
                snapshot.schedulerDiscarded(), snapshot.schedulerAlgebraExact(),
                snapshot.accountedBytes(), snapshot.measurementStartAccountedBytes(),
                this.g6MatrixMeasurementAccountedBytes,
                snapshot.blockSamples(), snapshot.blockP95Submits(),
                snapshot.blockP99Submits(), snapshot.blockSla(),
                snapshot.staticSourceSamples(), snapshot.staticSourceP95Submits(),
                snapshot.staticSourceP99Submits(), snapshot.staticSourceSla(),
                snapshot.scrollSamples(), snapshot.scrollP95Submits(),
                snapshot.scrollP99Submits(), snapshot.scrollSla(),
                snapshot.fullResetSamples(), snapshot.fullResetP95Submits(),
                snapshot.fullResetP99Submits(), snapshot.fullResetSla()
        );
    }

    private void logG6MatrixFinalCensusFailure(final G6MatrixFinalCensus census) {
        Metallum.LOGGER.error(
                "METALLUM_BENCHMARK EVENT=GI_G6_MATRIX_FINAL_CENSUS route={} "
                        + "queue_pending={} queue_in_flight={} queue_queued={} "
                        + "queue_completed={} queue_discarded={} queue_algebra={} "
                        + "queue_converged={} accounted_current={} accounted_start={} "
                        + "accounted_expected_start={} accounted_delta={} accounting_stable={} "
                        + "block_change_samples={} block_change_p95_submits={} "
                        + "block_change_p99_submits={} block_change_sla={} "
                        + "static_source_samples={} static_source_p95_submits={} "
                        + "static_source_p99_submits={} static_source_sla={} "
                        + "scroll_samples={} scroll_p95_submits={} scroll_p99_submits={} "
                        + "scroll_sla={} full_reset_samples={} full_reset_p95_submits={} "
                        + "full_reset_p99_submits={} full_reset_sla={} "
                        + "latency_census_complete={} status=FAIL contract=6",
                this.route.routeId(), census.queuePending(), census.queueInFlight(),
                census.queueQueued(), census.queueCompleted(), census.queueDiscarded(),
                census.queueAlgebra(), census.queueConverged(), census.accountedCurrent(),
                census.accountedStart(), census.accountedExpectedStart(),
                census.accountedDelta(), census.accountingStable(),
                census.blockChangeSamples(), census.blockChangeP95Submits(),
                census.blockChangeP99Submits(), census.blockChangeSla(),
                census.staticSourceSamples(), census.staticSourceP95Submits(),
                census.staticSourceP99Submits(), census.staticSourceSla(),
                census.scrollSamples(), census.scrollP95Submits(),
                census.scrollP99Submits(), census.scrollSla(),
                census.fullResetSamples(), census.fullResetP95Submits(),
                census.fullResetP99Submits(), census.fullResetSla(),
                census.latencyCensusComplete()
        );
    }

    private String completeG6Matrix() {
        if (this.route.g6Matrix() == null) return null;
        if (this.g6MatrixReceiptMask != G6_MATRIX_RECEIPT_ALL
                || this.g6MatrixServerTaskPending.get()
                || this.g6MatrixAwaitingClientAction != null
                || this.g6MatrixAwaitingRecovery != null
                || this.g6MatrixResourceReload != null
                || !this.g6MatrixNetherPrepared
                || this.g6MatrixNetherChunkForcedByBenchmark) {
            return "G6 matrix did not complete every ordered live-update receipt: mask="
                    + this.g6MatrixReceiptMask;
        }
        GiLiveRuntime.FinalSnapshot snapshot = GiLiveRuntime.finalSnapshot();
        G6MatrixFinalCensus census = g6MatrixFinalCensus(snapshot);
        if (!census.passed()) {
            logG6MatrixFinalCensusFailure(census);
            return "G6 matrix final queue/SLA/accounting census is incomplete; "
                    + "see GI_G6_MATRIX_FINAL_CENSUS";
        }
        this.g6MatrixFinalValidated = true;
        return null;
    }

    private void driveNetherLavaStress(final Minecraft minecraft) {
        if (this.route == null || !"nether-lava-stress-v1".equals(this.route.routeId())) {
            return;
        }
        String rotateEnv = System.getenv("METALLUM_BENCHMARK_NETHER_ROTATE");
        if (rotateEnv == null || !"1".equals(rotateEnv)) {
            return;
        }
        if (minecraft.player == null) {
            return;
        }
        float yaw = this.route.yaw() + this.segmentFrame * 0.05f;
        minecraft.player.setYRot(yaw);
        minecraft.player.yRotO = yaw;
    }

    private void applyL6DynamicShadowMotion(final Minecraft minecraft, final int frame) {
        L6DynamicShadowConfig config = this.route.l6DynamicShadow();
        if (config == null || minecraft.player == null || minecraft.level == null) {
            return;
        }
        double orbitPhase = Math.TAU * frame / config.orbitPeriodFrames();
        double x = this.route.x() + config.orbitRadius() * (Math.cos(orbitPhase) - 1.0);
        double z = this.route.z() + config.orbitRadius() * Math.sin(orbitPhase);
        float yaw = this.route.yaw() + config.orbitYawAmplitudeDegrees() * (float) Math.sin(orbitPhase);
        float pitch = Mth.clamp(
                this.route.pitch() + config.orbitPitchAmplitudeDegrees() * (float) Math.sin(orbitPhase),
                -90.0F,
                90.0F
        );
        minecraft.player.setPos(x, this.route.y(), z);
        minecraft.player.xOld = x;
        minecraft.player.yOld = this.route.y();
        minecraft.player.zOld = z;
        minecraft.player.setYRot(yaw);
        minecraft.player.setXRot(pitch);
        minecraft.player.yRotO = yaw;
        minecraft.player.xRotO = pitch;

        for (int index = 0; index < this.l6ProbeEntities.size(); index++) {
            ItemEntity probe = this.l6ProbeEntities.get(index);
            if (probe.isRemoved()) {
                continue;
            }
            double phase = Math.TAU * frame / config.probePeriodFrames()
                    + Math.TAU * index / config.probeCount();
            double probeX = config.probeOriginX() + config.probeRadius() * Math.cos(phase);
            double probeY = config.probeOriginY()
                    + config.probeVerticalAmplitude() * Math.sin(phase * 2.0);
            double probeZ = config.probeOriginZ() + config.probeRadius() * Math.sin(phase);
            probe.xOld = probe.getX();
            probe.yOld = probe.getY();
            probe.zOld = probe.getZ();
            probe.setPos(probeX, probeY, probeZ);
            probe.setDeltaMovement(0.0, 0.0, 0.0);
        }

    }

    private void restoreL6DynamicShadowMotion(final Minecraft minecraft) {
        if (!this.l6DynamicReady || minecraft.player == null) {
            return;
        }
        this.l6MotionFrame = 0;
        applyL6DynamicShadowMotion(minecraft, 0);
    }

    private void clearL6DynamicShadowRoute(final Minecraft minecraft) {
        restoreL6DynamicShadowMotion(minecraft);
        for (ItemEntity probe : this.l6ProbeEntities) probe.discard();
        this.l6ProbeEntities.clear();
        if (this.l6OriginalMainHandCaptured && minecraft.player != null) {
            minecraft.player.setItemInHand(InteractionHand.MAIN_HAND, this.l6OriginalMainHand);
        }
        this.l6OriginalMainHand = ItemStack.EMPTY;
        this.l6OriginalMainHandCaptured = false;
        this.l6DynamicReady = false;
        this.g6MatrixReady = false;
        this.l6MotionFrame = 0;
    }

    private String runtimeSettingsMismatch(final Minecraft minecraft) {
        String pacingMismatch = runtimePacingMismatch(minecraft);
        if (pacingMismatch != null) {
            return pacingMismatch;
        }
        Window window = minecraft.getWindow();
        if (minecraft.options.framerateLimit().get() != this.expectedMaxFps
                || minecraft.options.renderDistance().get() != this.expectedRenderDistance
                || minecraft.options.simulationDistance().get() != this.expectedSimulationDistance
                || minecraft.options.particles().get().ordinal() != this.expectedParticles
                || minecraft.options.mipmapLevels().get() != this.expectedMipmapLevels
                || minecraft.options.biomeBlendRadius().get() != this.expectedBiomeBlendRadius
                || minecraft.options.cloudRange().get() != this.expectedCloudRange
                || minecraft.options.guiScale().get() != this.expectedConfiguredGuiScale
                || minecraft.options.enableVsync().get() != this.expectedVsync
                || minecraft.options.ambientOcclusion().get() != this.expectedAmbientOcclusion
                || Double.compare(
                        minecraft.options.entityDistanceScaling().get(),
                        this.expectedEntityDistanceScaling
                ) != 0
                || !minecraft.options.graphicsPreset().get().getSerializedName().equals(
                        this.expectedGraphicsPreset
                )
                || !minecraft.options.cloudStatus().get().getSerializedName().equals(
                        this.expectedCloudsMode
                )) {
            return "live Minecraft rendering options differ from the tracked settings: "
                    + "maxFps=" + minecraft.options.framerateLimit().get()
                    + ", render/sim=" + minecraft.options.renderDistance().get() + "/" + minecraft.options.simulationDistance().get()
                    + ", particles/mips/blend=" + minecraft.options.particles().get().ordinal() + "/" + minecraft.options.mipmapLevels().get() + "/" + minecraft.options.biomeBlendRadius().get()
                    + ", cloudRange/gui=" + minecraft.options.cloudRange().get() + "/" + minecraft.options.guiScale().get()
                    + ", vsync/AO=" + minecraft.options.enableVsync().get() + "/" + minecraft.options.ambientOcclusion().get()
                    + ", entityScale=" + minecraft.options.entityDistanceScaling().get()
                    + ", preset/clouds=" + minecraft.options.graphicsPreset().get().getSerializedName() + "/" + minecraft.options.cloudStatus().get().getSerializedName();
        }
        if (window.getGuiScale() <= 0) {
            return "resolved GUI scale is invalid";
        }
        List<String> selectedPacks = List.copyOf(
                minecraft.getResourcePackRepository().getSelectedIds()
        );
        if (!selectedPacks.equals(this.expectedResourcePackIds)) {
            return "active resource packs differ from settings (expected "
                    + this.expectedResourcePackIds + ", found " + selectedPacks + ")";
        }
        return null;
    }

    private String runtimePacingMismatch(final Minecraft minecraft) {
        Window window = minecraft.getWindow();
        minecraft.getFramerateLimitTracker().onInputReceived();
        if (!minecraft.isWindowActive()) {
            return "benchmark window is not active";
        }
        if (window.isIconified()) {
            return "benchmark window is iconified";
        }
        if (!this.display.isExclusiveTarget(window)) {
            return "benchmark lost exclusive fullscreen on the target display";
        }
        if (!"NONE".equals(minecraft.getFramerateLimitTracker().getThrottleReason().name())) {
            return "benchmark framerate is throttled by "
                    + minecraft.getFramerateLimitTracker().getThrottleReason();
        }
        if (minecraft.getFramerateLimitTracker().getFramerateLimit() != this.expectedMaxFps) {
            return "effective framerate limit differs from settings (expected "
                    + this.expectedMaxFps + ", found "
                    + minecraft.getFramerateLimitTracker().getFramerateLimit() + ")";
        }
        return null;
    }

    private void restoreBenchmarkWindowFocus(final Minecraft minecraft) {
        if (!shouldRequestBenchmarkWindowFocus(
                minecraft.isWindowActive(),
                this.stageFrames
        )) {
            return;
        }
        Window window = minecraft.getWindow();
        GLFW.glfwFocusWindow(window.handle());
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=WINDOW_FOCUS_REQUEST frame={} glfw_focused={}",
                this.stageFrames,
                GLFW.glfwGetWindowAttrib(window.handle(), GLFW.GLFW_FOCUSED) == GLFW.GLFW_TRUE
        );
    }

    static boolean shouldRequestBenchmarkWindowFocus(
            final boolean windowActive,
            final int stageFrames
    ) {
        return !windowActive
                && stageFrames >= 0
                && stageFrames % WINDOW_FOCUS_RETRY_INTERVAL_FRAMES == 0;
    }

    static boolean shouldCloseBenchmarkTiming(
            final boolean measureEndBoundary,
            final int admittedFrames,
            final int requiredFrames
    ) {
        return measureEndBoundary && requiredFrames > 0 && admittedFrames == requiredFrames;
    }

    private String clientIdentityMismatch(final Minecraft minecraft) {
        if (!this.route.playerName().equals(minecraft.getUser().getName())
                || !this.route.playerUuid().equals(minecraft.getUser().getProfileId())
                || !this.route.playerName().equals(minecraft.player.getGameProfile().name())
                || !this.route.playerUuid().equals(minecraft.player.getGameProfile().id())) {
            return "benchmark client player identity differs from the route";
        }
        return null;
    }

    private boolean samePose(final Entity entity) {
        boolean rotating = "nether-lava-stress-v1".equals(this.route.routeId())
                && "1".equals(System.getenv("METALLUM_BENCHMARK_NETHER_ROTATE"));
        return Math.abs(entity.getX() - this.route.x()) <= this.route.positionEpsilon()
                && Math.abs(entity.getY() - this.route.y()) <= this.route.positionEpsilon()
                && Math.abs(entity.getZ() - this.route.z()) <= this.route.positionEpsilon()
                && (rotating || (Math.abs(Mth.wrapDegrees(entity.getYRot() - this.route.yaw()))
                <= this.route.angleEpsilon()
                && Math.abs(Mth.wrapDegrees(entity.getXRot() - this.route.pitch()))
                <= this.route.angleEpsilon()));
    }

    private String routePose() {
        return this.route.x() + "," + this.route.y() + "," + this.route.z()
                + ";" + this.route.yaw() + "," + this.route.pitch();
    }

    private static String entityPose(final Entity entity) {
        return entity.getX() + "," + entity.getY() + "," + entity.getZ()
                + ";" + entity.getYRot() + "," + entity.getXRot();
    }

    private void startSegment() {
        BenchmarkScalingMode mode = this.sequence.get(this.segmentIndex);
        TorchEpochTelemetry.abort();
        L6DynamicShadowBenchmarkTelemetry.abort();
        SodiumRelightOracle.abortObservation();
        SodiumRelightFastPath.abortObservation();
        this.torchEpochServerTaskPending.set(false);
        this.torchEpochRequested = false;
        this.torchEpochAppliedLogged = false;
        this.torchEpochRemovalRequested = false;
        this.torchEpochRemovedLogged = false;
        this.torchEpochFinished = false;
        this.torchEpochToken = 0L;
        this.torchEpochRemovalToken = 0L;
        this.completedTorchEpochToken = 0L;
        this.torchEpochFailure = null;
        this.torchEpochAppliedMeasuredFrame = -1;
        this.torchEpochRemovedMeasuredFrame = -1;
        this.visualProbeReadyMeasuredFrame = -1;
        this.visualProbeCpuCoverageWaitStartedMeasuredFrame = -1;
        this.visualProbeGpuFieldProbeRequestedMeasuredFrame = -1;
        this.visualProbeGpuFieldProbeCompleted = false;
        this.visualProbePreTorchFieldGeneration = -1L;
        this.visualProbePreTorchSourceTick = -1L;
        this.visualProbeMotionBaselineBindings = -1L;
        this.visualProbeMotionBaselineZeroBindings = -1L;
        this.visualProbeMotionBaselineFieldBindings = -1L;
        this.visualProbeMotionCompleted = false;
        this.g6MatrixReceiptMask = 0;
        this.g6MatrixOrbitFieldGeneration = -1L;
        this.g6MatrixOrbitBlockSamples = -1L;
        this.g6MatrixOrbitStaticSourceSamples = -1L;
        this.g6MatrixOrbitScrollSamples = -1L;
        this.g6MatrixOrbitFullResetSamples = -1L;
        this.g6MatrixOrbitStarted = false;
        this.g6MatrixServerTaskPending.set(false);
        this.g6MatrixCompletedServerAction = null;
        this.g6MatrixServerFailure = null;
        this.g6MatrixAwaitingClientAction = null;
        this.g6MatrixActiveRequestedFrame = 0;
        this.g6MatrixStreamIndex = -1;
        this.g6MatrixStreamTargetOffset = 0;
        this.g6MatrixStreamTargetYOffset = 0;
        this.g6MatrixResourceReload = null;
        this.g6MatrixChunkReloadRequested = false;
        this.g6ReloadAwaitingGeneration = -1L;
        this.g6MatrixResourceReloadRequested = false;
        this.g6MatrixAwaitingRecovery = null;
        this.g6MatrixRecoveryFieldGeneration = -1L;
        this.g6MatrixRecoverySampleCount = -1L;
        this.g6MatrixRecoveryLatencyClass = G6_MATRIX_LATENCY_NONE;
        this.g6MatrixRecoveryActionVisible = false;
        this.g6MatrixRecoveryRequiresTerrainBinding = false;
        this.g6MatrixRecoveryTerrainSubmit = -1L;
        this.g6MatrixRecoveryTerrainDeviceGeneration = -1L;
        this.g6MatrixRecoveryTerrainFieldGeneration = -1L;
        this.g6MatrixRecoveryTerrainSourceTick = -1L;
        this.g6MatrixRecoveryReceiptBit = 0;
        this.g6MatrixRecoveryRequestedFrame = 0;
        this.g6MatrixRecoveryDeadline = 0;
        this.g6MatrixMeasurementAccountedBytes = -1L;
        this.g6MatrixFinalValidated = false;
        if (!this.g4ModePreapplied) {
            mode.apply();
        }
        GiTransportRuntime.beginBenchmarkWarmup();
        GiLiveRuntime.beginBenchmarkWarmup();
        MetalGpuTiming.beginBenchmarkWarmup(this.segmentIndex, mode.name());
        this.segmentFrame = 0;
        this.measuredFrames = 0;
        this.consecutiveRejectedSourceFrames = 0;
        this.reportWaitFrames = 0;
        this.reportWaitStartedNanos = 0L;
        java.util.Arrays.fill(this.measurementSourceDispositions, 0L);
        this.segmentPhase = SegmentPhase.WARMUP;
        this.boundaryCheckEvent = null;
        this.boundaryCheckFrames = 0;
        this.boundaryCheckToken = 0L;
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=SEGMENT_START index={} total={} mode={} warmup={} measure={}",
                this.segmentIndex + 1,
                this.sequence.size(),
                mode,
                this.warmupFrames,
                this.measureFrames
        );
    }

    private void logSegmentEvent(final String event) {
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT={} index={} mode={} presented_frame={}",
                event,
                this.segmentIndex + 1,
                this.sequence.get(this.segmentIndex),
                this.segmentFrame
        );
    }

    /**
     * A reflection comparison is meaningful only after the single frozen field is bound.
     * Ordinary benchmark runs preserve the explicit OFF default and merely record it.
     */
    private @org.jspecify.annotations.Nullable String verifyVertexReflectionAdmission() {
        boolean enabled = VertexReflectionExperiment.isRuntimeEnabled();
        boolean faceAware = WaterReflectionQualityConfig.isFaceAwareAppearanceEnabled();
        boolean firstSurface = WaterReflectionQualityConfig.isFirstSurfaceBiasedIntegrationEnabled();
        boolean representationConfidence = WaterReflectionQualityConfig.isRepresentationConfidenceEnabled();
        FrozenReflectionFieldController.Snapshot snapshot = FrozenReflectionFieldController.global().snapshot();
        boolean ready = snapshot.state() == FrozenReflectionFieldController.State.READY;
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=VERTEX_REFLECTION_ADMISSION enabled={} state={} ready={} generation={}/{} origin=[{},{},{}] sections={}/{}/{} expected={} invalidation={} quality_face_aware={} quality_first_surface={} quality_confidence={}",
                enabled,
                snapshot.state(),
                ready,
                snapshot.worldGeneration(),
                snapshot.fieldGeneration(),
                snapshot.originX(), snapshot.originY(), snapshot.originZ(),
                snapshot.publishedContent(), snapshot.knownEmpty(), snapshot.unavailable(), snapshot.expectedSections(),
                snapshot.invalidationReason(),
                faceAware,
                firstSurface,
                representationConfidence
        );
        if (enabled && !ready) {
            return "vertex reflection experiment was enabled but its frozen field was not READY";
        }
        if (enabled && (!matchesBooleanEnvironment(
                "METALLUM_BENCHMARK_WATER_REFLECTION_FACE_AWARE", faceAware)
                || !matchesBooleanEnvironment(
                        "METALLUM_BENCHMARK_WATER_REFLECTION_FIRST_SURFACE", firstSurface)
                || !matchesBooleanEnvironment(
                        "METALLUM_BENCHMARK_WATER_REFLECTION_CONFIDENCE", representationConfidence))) {
            return "vertex reflection quality did not match the benchmark launch contract";
        }
        return null;
    }

    private @org.jspecify.annotations.Nullable String verifyGiLiveWarmupAdmission() {
        if (!GiLiveRuntime.isRequested()) return null;
        GiLiveRuntime.FinalSnapshot snapshot = GiLiveRuntime.finalSnapshot();
        long currentDeviceGeneration = GiLiveRuntime.deviceGeneration();
        if (GiLiveRuntime.admissionState() == GiLiveRuntime.AdmissionState.INVALID) {
            return "G6 warmup became invalid: " + GiLiveRuntime.invalidReason() + "; "
                    + giG6CensusSummary(snapshot, currentDeviceGeneration)
                    + "; " + giG6RuntimeSummary();
        }
        if (GiLiveRuntime.admissionState() != GiLiveRuntime.AdmissionState.READY
                || !snapshot.admissionReceiptEmitted()
                || snapshot.admissionDeviceGeneration() != currentDeviceGeneration
                || snapshot.admissionSubmitIndex() < 0L) {
            return "G6 warmup ended without a current admission receipt; "
                    + giG6CensusSummary(snapshot, currentDeviceGeneration)
                    + "; " + giG6RuntimeSummary();
        }
        if (giQualityStaticRoute()
                && !visualProbeCurrentAllCascadeReceipt(snapshot, currentDeviceGeneration)) {
            return "G7 static quality route did not begin measurement with an exact current all-cascade binding; "
                    + giG6CensusSummary(snapshot, currentDeviceGeneration);
        }
        return null;
    }

    private static String giG6CensusSummary(
            final GiLiveRuntime.FinalSnapshot snapshot,
            final long currentDeviceGeneration
    ) {
        return String.format(
                Locale.ROOT,
                "state=%s current_device=%d telemetry_device=%d admission=%s/%d/%d "
                        + "ready=%d in_flight=%s field=%d source=%d stale=%d rejected=%d "
                        + "terrain=%s/%d/%d bind=%d carrier=%s frame=%s terrain_ready=%d "
                        + "terrain_exact=%s terrain_visible=%d terrain_field=%d "
                        + "terrain_source=%d bytes=%d "
                        + "block_samples=%d block_p95=%d block_p99=%d block_sla=%s "
                        + "static_samples=%d static_p95=%d static_p99=%d static_sla=%s "
                        + "scroll_samples=%d scroll_p95=%d scroll_p99=%d scroll_sla=%s "
                        + "reset_samples=%d reset_p95=%d reset_p99=%d reset_sla=%s "
                        + "queue=%d/%d/%d/%d/%d queue_exact=%s measurement_bytes=%d",
                GiLiveRuntime.admissionState(), currentDeviceGeneration,
                snapshot.deviceGeneration(), snapshot.admissionReceiptEmitted(),
                snapshot.admissionDeviceGeneration(), snapshot.admissionSubmitIndex(),
                snapshot.readyMask(), snapshot.buildInFlight(), snapshot.fieldGeneration(),
                snapshot.sourceTick(), snapshot.staleRejects(), snapshot.rejectedCount(),
                snapshot.latestTerrainBindingObserved(),
                snapshot.latestTerrainDeviceGeneration(), snapshot.latestTerrainSubmitIndex(),
                snapshot.latestTerrainBindStatus(), snapshot.latestTerrainCarrierSafe(),
                snapshot.latestTerrainFrameCompatible(), snapshot.latestTerrainReadyMask(),
                snapshot.latestTerrainExactMaskNonzero(),
                snapshot.latestTerrainVisibleMask(),
                snapshot.latestTerrainFieldGeneration(), snapshot.latestTerrainSourceTick(),
                snapshot.accountedBytes(), snapshot.blockSamples(), snapshot.blockP95Submits(),
                snapshot.blockP99Submits(), snapshot.blockSla(),
                snapshot.staticSourceSamples(), snapshot.staticSourceP95Submits(),
                snapshot.staticSourceP99Submits(), snapshot.staticSourceSla(),
                snapshot.scrollSamples(), snapshot.scrollP95Submits(),
                snapshot.scrollP99Submits(), snapshot.scrollSla(),
                snapshot.fullResetSamples(), snapshot.fullResetP95Submits(),
                snapshot.fullResetP99Submits(), snapshot.fullResetSla(),
                snapshot.schedulerQueued(), snapshot.schedulerCompleted(),
                snapshot.schedulerDiscarded(), snapshot.schedulerPending(),
                snapshot.schedulerInFlight(), snapshot.schedulerAlgebraExact(),
                snapshot.measurementStartAccountedBytes()
        );
    }

    private static String giG6RuntimeSummary() {
        MetalDevice device = MetalDevice.getInstance();
        return device == null ? "metal_device=null" : device.giLiveDebugSummary();
    }

    private static boolean matchesBooleanEnvironment(final String name, final boolean actual) {
        String expected = System.getenv(name);
        return expected == null || Boolean.parseBoolean(expected) == actual;
    }

    private String completeL6DynamicShadowCoverage() {
        if (this.route.l6DynamicShadow() == null) {
            return null;
        }
        L6DynamicShadowBenchmarkTelemetry.Snapshot snapshot =
                L6DynamicShadowBenchmarkTelemetry.end();
        Metallum.LOGGER.info(
                "METALLUM_BENCHMARK EVENT=L6_DYNAMIC_COVERAGE route={} frames={} held_admitted_frames={} held_ready_frames={} dispatch_frames={} candidates_min={} candidates_max={} selected_min={} selected_max={} dropped_min={} dropped_max={} rays_min={} rays_max={} ready_min={} ready_max={} fallback_total={} coverage_miss_total={} failure_total={} pages_bytes_min={} pages_bytes_max={}",
                this.route.routeId(),
                snapshot.frames(),
                snapshot.heldAdmittedFrames(),
                snapshot.heldReadyFrames(),
                snapshot.dispatchFrames(),
                snapshot.candidatesMin(),
                snapshot.candidatesMax(),
                snapshot.selectedMin(),
                snapshot.selectedMax(),
                snapshot.droppedMin(),
                snapshot.droppedMax(),
                snapshot.raysMin(),
                snapshot.raysMax(),
                snapshot.readyMin(),
                snapshot.readyMax(),
                snapshot.fallbackTotal(),
                snapshot.coverageMissTotal(),
                snapshot.asyncFailureTotal(),
                snapshot.pageBytesMin(),
                snapshot.pageBytesMax()
        );
        if (snapshot.frames() != this.measureFrames) {
            return "L6 dynamic coverage observed " + snapshot.frames()
                    + " of " + this.measureFrames + " measured frames";
        }
        if (snapshot.heldAdmittedFrames() != this.measureFrames
                || snapshot.heldReadyFrames() != this.measureFrames
                || snapshot.dispatchFrames() != this.measureFrames) {
            return "L6 held dynamic shadow was not READY on every measured frame";
        }
        if (snapshot.fallbackTotal() != 0L
                || snapshot.coverageMissTotal() != 0L
                || snapshot.asyncFailureTotal() != 0L) {
            return "L6 dynamic coverage recorded fallback, coverage miss, or async failure";
        }
        return null;
    }

    private void fail(final Minecraft minecraft, final String reason) {
        Metallum.LOGGER.error("METALLUM_BENCHMARK EVENT=FAIL reason={}", reason);
        finish(minecraft);
    }

    private void finish(final Minecraft minecraft) {
        if (this.stage == Stage.STOPPING) {
            return;
        }
        this.stage = Stage.STOPPING;
        if (this.visualImageProbe != null) {
            this.visualImageProbe.close();
            this.visualImageProbe = null;
        }
        if (TorchEpochTelemetry.snapshot().active()) {
            TorchEpochTelemetry.abort();
        }
        L6DynamicShadowBenchmarkTelemetry.abort();
        SodiumRelightOracle.abortObservation();
        SodiumRelightFastPath.abortObservation();
        if (this.nightStability != null) this.nightStability.restore(minecraft);
        restoreSurvivalGuard(minecraft);
        restoreG6MatrixNetherPreparation(minecraft);
        clearL6DynamicShadowRoute(minecraft);
        if (this.originalClientStateCaptured && this.originalCameraType != null) {
            minecraft.options.setCameraType(this.originalCameraType);
            if (this.originalCameraEntity != null) {
                minecraft.setCameraEntity(this.originalCameraEntity);
            }
        }
        minecraft.getWindow().setPreferredFullscreenVideoMode(this.originalFullscreenMode);
        BenchmarkScalingMode.clearOverrides();
        if (this.resolutionOverlayOverridden) {
            MetalFxUpscaling.setResolutionOverlayEnabled(this.originalResolutionOverlayEnabled);
            this.resolutionOverlayOverridden = false;
        }
        minecraft.stop();
    }

    private void lockPlayerPose(final Minecraft minecraft) {
        if (this.route == null || minecraft.player == null) {
            return;
        }
        if (this.route.g6Matrix() != null && this.segmentPhase == SegmentPhase.MEASURE) {
            return;
        }
        if (this.route.l6DynamicShadow() == null) {
            double x = this.route.x();
            double y = this.route.y();
            double z = this.route.z();
            minecraft.player.setPos(x, y, z);
            minecraft.player.xOld = x;
            minecraft.player.yOld = y;
            minecraft.player.zOld = z;
            minecraft.player.setDeltaMovement(0.0, 0.0, 0.0);
        }
        boolean rotating = "nether-lava-stress-v1".equals(this.route.routeId())
                && "1".equals(System.getenv("METALLUM_BENCHMARK_NETHER_ROTATE"));
        if (this.route.l6DynamicShadow() == null && !rotating) {
            float yaw = this.route.yaw();
            float pitch = this.route.pitch();
            minecraft.player.setYRot(yaw);
            minecraft.player.setXRot(pitch);
            minecraft.player.yRotO = yaw;
            minecraft.player.xRotO = pitch;
        }
    }

    private void maintainSurvivalGuard(final Minecraft minecraft) {
        if (this.survivalGuardApplied) {
            return;
        }
        IntegratedServer server = minecraft.getSingleplayerServer();
        if (server == null || minecraft.player == null) {
            this.survivalGuardFailure = "benchmark requires an integrated singleplayer server";
            return;
        }
        UUID playerId = minecraft.player.getUUID();
        if (this.guardedPlayerId != null && !this.guardedPlayerId.equals(playerId)) {
            this.survivalGuardFailure = "benchmark player identity changed";
            return;
        }
        this.guardedPlayerId = playerId;
        if (!this.survivalGuardTaskPending.compareAndSet(false, true)) {
            return;
        }
        server.executeIfPossible(() -> {
            try {
                ServerPlayer player = server.getPlayerList().getPlayer(playerId);
                if (player == null) {
                    this.survivalGuardFailure = "benchmark server player is unavailable";
                    return;
                }
                if (!this.survivalGuardApplied) {
                    this.originalInvulnerable = player.isInvulnerable();
                    this.originalHealth = player.getHealth();
                    this.originalFoodLevel = player.getFoodData().getFoodLevel();
                    this.originalSaturation = player.getFoodData().getSaturationLevel();
                    this.survivalGuardApplied = true;
                    Metallum.LOGGER.info(
                            "METALLUM_BENCHMARK EVENT=SURVIVAL_GUARD_APPLIED player={} original_health={}",
                            playerId,
                            this.originalHealth
                    );
                }
                player.setInvulnerable(true);
                player.setHealth(player.getMaxHealth());
                player.getFoodData().setFoodLevel(20);
                player.getFoodData().setSaturation(20.0f);
            } catch (RuntimeException exception) {
                this.survivalGuardFailure = "benchmark survival guard failed: " + exception.getClass().getSimpleName();
                Metallum.LOGGER.error("METALLUM_BENCHMARK survival guard failed", exception);
            } finally {
                this.survivalGuardTaskPending.set(false);
            }
        });
    }

    private void restoreSurvivalGuard(final Minecraft minecraft) {
        IntegratedServer server = minecraft.getSingleplayerServer();
        UUID playerId = this.guardedPlayerId;
        if (server == null || playerId == null) {
            return;
        }
        server.executeBlocking(() -> {
            // executeBlocking is ordered after any already queued guard task.
            // Checking inside the server task closes the shutdown race where
            // the initial guard was applied just after finish() began.
            if (!this.survivalGuardApplied) {
                return;
            }
            ServerPlayer player = server.getPlayerList().getPlayer(playerId);
            if (player == null) {
                return;
            }
            player.setInvulnerable(this.originalInvulnerable);
            player.setHealth(Math.min(this.originalHealth, player.getMaxHealth()));
            player.getFoodData().setFoodLevel(this.originalFoodLevel);
            player.getFoodData().setSaturation(this.originalSaturation);
            Metallum.LOGGER.info(
                    "METALLUM_BENCHMARK EVENT=SURVIVAL_GUARD_RESTORED player={} health={}",
                    playerId,
                    this.originalHealth
            );
        });
        this.survivalGuardApplied = false;
        this.survivalGuardTaskPending.set(false);
    }

    private void transition(final Stage next) {
        this.stage = next;
        this.stageFrames = 0;
        if (next == Stage.WAIT_ROUTE) {
            this.g4SourceReceiptFrames = 0;
        }
    }
}
