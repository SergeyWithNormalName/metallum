package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.lighting.AdvancedLight;
import com.metallum.client.lighting.LightFrameSnapshot;
import com.metallum.client.lighting.LightSourceKind;
import com.metallum.client.lighting.LocalShadowSourceClass;
import com.metallum.client.lighting.MinecraftLightPolicy;
import com.metallum.client.lighting.shader.AdvancedLightingBindingAbi;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.framegraph.AdvancedLightingFrameGraph;
import com.metallum.client.metal.render.mtl.MTLCommandBuffer;
import com.metallum.client.renderer.AdaptiveLocalLighting;
import com.metallum.client.renderer.AdvancedLightingLayout;
import com.metallum.client.renderer.LightingPreset;
import com.metallum.client.renderer.RendererConfig;
import com.metallum.client.renderer.temporal.FrameState;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.util.Objects;

/** Owns one size-generation of native clustered-lighting buffers and its Java upload packet. */
final class AdvancedLightingGpuResources implements AutoCloseable {
    static final int STATUS_OK = 1;
    static final int STATUS_RING_SLOT_BUSY = -12;
    static final int EMPTY_PRODUCTION_PASS_COUNT = 3;
    static final int PRODUCTION_PASS_COUNT = 4;
    static final int PRODUCTION_ENCODER_COUNT = 2;
    static final int RESIDENT_PSO_COUNT = 9;
    static final int PRODUCTION_WORK_QUEUE_COUNT = 2;

    private static final int BATCH_MAGIC = 0x31424c4d;
    private static final boolean DENSE_STATIC_RECEIVER_REQUESTED =
            AdaptiveLocalLighting.distantStaticReceiverRequested();
    private static final int STATIC_SHADOW_SOURCE_FLAG = 1 << 2;
    private static final int NATIVE_LAYOUT_BYTES = 128;
    private static final int COMPLETED_STATS_BYTES = 128;

    private static final int BUFFER_LIGHTS = 0;
    private static final int BUFFER_HEADERS = 1;
    private static final int BUFFER_INDICES = 2;
    private static final int BUFFER_PARAMS = 3;
    private static final int BUFFER_STATISTICS = 4;
    private static final int BUFFER_SCRATCH = 5;
    private static final int BUFFER_L6_TEMPORAL_PARAMS = 6;
    private static final int BUFFER_WORLD_LIGHTS = 7;

    private static final ValueLayout.OfInt LE_INT = ValueLayout.JAVA_INT
            .withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfLong LE_LONG = ValueLayout.JAVA_LONG
            .withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfFloat LE_FLOAT = ValueLayout.JAVA_FLOAT
            .withOrder(ByteOrder.LITTLE_ENDIAN);

    record Bindings(
            MemorySegment params,
            MemorySegment lights,
            MemorySegment worldLights,
            MemorySegment headers,
            MemorySegment indices,
            MemorySegment l6TemporalParams
    ) {
        Bindings {
            requireHandle(params, "lighting params");
            requireHandle(lights, "GPU lights");
            requireHandle(worldLights, "GPU world lights");
            requireHandle(headers, "compact cluster headers");
            requireHandle(indices, "cluster indices");
            requireHandle(l6TemporalParams, "L6 temporal params");
        }
    }

    record FrameUpload(MemorySegment packet, int lightCount, long uploadBytes, int dispatchCount) {
        FrameUpload {
            Objects.requireNonNull(packet, "packet");
            if (packet.byteSize() != uploadBytes || lightCount < 0 || uploadBytes <= 0L
                    || dispatchCount != productionDispatchCount(lightCount)) {
                throw new IllegalArgumentException("Invalid Advanced frame upload declaration");
            }
        }
    }

    private final AdvancedLightingLayout.Budget budget;
    private final long generation;
    private final Arena arena;
    private final MemorySegment uploadPacket;
    private final MemorySegment completedStats;
    private final Bindings bindings;
    private MemorySegment context;
    private boolean adaptiveLocalShadowsLogged;

    private AdvancedLightingGpuResources(
            final AdvancedLightingLayout.Budget budget,
            final long generation,
            final Arena arena,
            final MemorySegment uploadPacket,
            final MemorySegment completedStats,
            final Bindings bindings,
            final MemorySegment context
    ) {
        this.budget = budget;
        this.generation = generation;
        this.arena = arena;
        this.uploadPacket = uploadPacket;
        this.completedStats = completedStats;
        this.bindings = bindings;
        this.context = context;
    }

    static void validateNativeAbi() {
        AdvancedLightingFrameGraph.initialize();
        int version = MetalNativeBridge.metallum_lighting_batch_abi_version_v1();
        if (version != AdvancedLightingBindingAbi.VERSION) {
            throw new IllegalStateException(
                    "Native Advanced lighting ABI version mismatch: " + version
            );
        }
        try (Arena probeArena = Arena.ofConfined()) {
            MemorySegment layout = probeArena.allocate(NATIVE_LAYOUT_BYTES, Long.BYTES);
            int status = MetalNativeBridge.metallum_lighting_layout_v1(layout);
            if (status != STATUS_OK) {
                throw new IllegalStateException(
                        "Native Advanced lighting layout query failed: " + status
                );
            }
            requireLayout(layout);
        }
    }

    static AdvancedLightingGpuResources create(
            final MemorySegment device,
            final long generation,
            final AdvancedLightingLayout.Budget budget
    ) {
        Objects.requireNonNull(budget, "budget");
        if (generation <= 0L) {
            throw new IllegalArgumentException("Lighting generation must be positive");
        }
        validateNativeAbi();
        MemorySegment context = MetalNativeBridge.metallum_lighting_create_context_v1(
                device,
                generation,
                budget.maxLights(),
                budget.indexCapacity(),
                budget.clustersX(),
                budget.clustersY(),
                budget.clustersZ()
        );
        if (MetalNativeBridge.isNullHandle(context)) {
            throw new IllegalStateException("Native Advanced lighting context creation failed");
        }

        Arena arena = null;
        try {
            requireBuffer(context, BUFFER_LIGHTS, budget.gpuLightBytes(), "GPU lights");
            requireBuffer(context, BUFFER_WORLD_LIGHTS, budget.gpuLightWorldBytes(), "GPU world lights");
            requireBuffer(context, BUFFER_HEADERS, budget.clusterHeaderBytes(), "cluster headers");
            requireBuffer(context, BUFFER_INDICES, budget.clusterIndexBytes(), "cluster indices");
            requireBuffer(context, BUFFER_PARAMS, AdvancedLightingLayout.LIGHTING_PARAMS_BYTES,
                    "lighting params");
            requireBuffer(context, BUFFER_STATISTICS, AdvancedLightingLayout.STATISTICS_BYTES,
                    "cluster statistics");
            requireBuffer(context, BUFFER_SCRATCH, budget.clusterScratchBytes(), "cluster scratch");
            requireBuffer(
                    context,
                    BUFFER_L6_TEMPORAL_PARAMS,
                    AdvancedLightingLayout.L6_TEMPORAL_PARAMS_RING_BYTES,
                    "L6 temporal params ring"
            );

            Bindings bindings = new Bindings(
                    buffer(context, BUFFER_PARAMS),
                    buffer(context, BUFFER_LIGHTS),
                    buffer(context, BUFFER_WORLD_LIGHTS),
                    buffer(context, BUFFER_HEADERS),
                    buffer(context, BUFFER_INDICES),
                    buffer(context, BUFFER_L6_TEMPORAL_PARAMS)
            );
            arena = Arena.ofShared();
            long packetCapacity = Math.addExact(
                    AdvancedLightingLayout.UPLOAD_HEADER_BYTES,
                    Math.multiplyExact((long) budget.maxLights(),
                            AdvancedLightingLayout.GPU_LIGHT_STRIDE)
            );
            MemorySegment uploadPacket = arena.allocate(packetCapacity, Long.BYTES);
            MemorySegment completedStats = arena.allocate(COMPLETED_STATS_BYTES, Long.BYTES);
            return new AdvancedLightingGpuResources(
                    budget,
                    generation,
                    arena,
                    uploadPacket,
                    completedStats,
                    bindings,
                    context
            );
        } catch (RuntimeException | Error failure) {
            if (arena != null) {
                arena.close();
            }
            MetalNativeBridge.metallum_lighting_release_context_v1(context);
            throw failure;
        }
    }

    long generation() {
        return this.generation;
    }

    AdvancedLightingLayout.Budget budget() {
        return this.budget;
    }

    Bindings bindings() {
        ensureOpen();
        return this.bindings;
    }

    FrameUpload encode(
            final LightFrameSnapshot snapshot,
            final FrameState frame,
            final boolean ambientOnlyTerrain
    ) {
        ensureOpen();
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(frame, "frame");
        int lightCount = snapshot.lights().size();
        if (lightCount > this.budget.maxLights()) {
            throw new IllegalArgumentException("Light snapshot exceeds the generation capacity");
        }
        if (frame.lightingGenerationId() != this.generation
                || frame.advancedLightingWork().lightCount() != lightCount) {
            throw new IllegalArgumentException("Light upload does not match its FrameState");
        }
        long byteSize = Math.addExact(
                AdvancedLightingLayout.UPLOAD_HEADER_BYTES,
                Math.multiplyExact((long) lightCount, AdvancedLightingLayout.GPU_LIGHT_STRIDE)
        );
        MemorySegment packet = this.uploadPacket.asSlice(0L, byteSize);
        packet.fill((byte) 0);
        putInt(packet, 0, BATCH_MAGIC);
        putInt(packet, 4, AdvancedLightingBindingAbi.VERSION);
        putInt(packet, 8, Math.toIntExact(byteSize));
        putInt(packet, 12, AdvancedLightingLayout.UPLOAD_HEADER_BYTES);
        putInt(packet, 16, AdvancedLightingLayout.GPU_LIGHT_STRIDE);
        putInt(packet, 20, lightCount);
        putInt(packet, 24, frame.inFlightSlot());
        boolean adaptiveLocalShadows = !ambientOnlyTerrain && adaptiveLocalShadows(frame);
        if (adaptiveLocalShadows && lightCount > 0 && !this.adaptiveLocalShadowsLogged) {
            this.adaptiveLocalShadowsLogged = true;
            Metallum.LOGGER.info("Adaptive local shadows enabled: preset={}, GI={}",
                    frame.lightingPreset(), RendererConfig.load().globalIllumination());
        }
        putInt(packet, 28, AdvancedLightingBindingAbi.batchFlags(
                adaptiveLocalShadows, DENSE_STATIC_RECEIVER_REQUESTED));
        putLong(packet, 32, frame.frameId());
        putLong(packet, 40, frame.submitIndex());
        putLong(packet, 48, frame.lightingGenerationId());

        boolean observeHalfDensity = HalfDiffuseRenderer.ENABLED && adaptiveLocalShadows;
        int halfStaticNearby = 0;
        FrameState.CameraPosition camera = frame.currentCameraPosition();
        int generationLow = (int) frame.lightingGenerationId();
        boolean nether = snapshot.world() != null && "minecraft:the_nether".equals(snapshot.world().dimensionId());
        for (int index = 0; index < lightCount; index++) {
            AdvancedLight light = snapshot.lights().get(index);
            long base = AdvancedLightingLayout.UPLOAD_HEADER_BYTES
                    + (long) index * AdvancedLightingLayout.GPU_LIGHT_STRIDE;
            putFloat(packet, base, relative(light.x(), camera.x(), "light x"));
            putFloat(packet, base + 4, relative(light.y(), camera.y(), "light y"));
            putFloat(packet, base + 8, relative(light.z(), camera.z(), "light z"));
            // Shape the direct light only. GI and shadow ownership still use the source snapshot.
            boolean lava = MinecraftLightPolicy.isLavaEmitter(light);
            float radius = directRadius(light.radius(), lava, nether);
            putFloat(packet, base + 12, Math.min(radius, (float) frame.farPlane()));
            putFloat(packet, base + 16, light.red());
            putFloat(packet, base + 20, lava ? (nether ? 0.225f : 0.145f) : light.green());
            putFloat(packet, base + 24, lava ? (nether ? 0.025f : 0.012f) : light.blue());
            putFloat(packet, base + 28, lava ? lavaIntensity(light.intensity(), nether) : light.intensity());
            putInt(packet, base + 32, (int) light.stableId());
            putInt(packet, base + 36, (int) (light.stableId() >>> 32));
            int sourceFlags = light.kind() == LightSourceKind.BLOCK ? 1 : 2;
            if (light.kind() == LightSourceKind.BLOCK
                    || light.shadowSourceClass() == LocalShadowSourceClass.CAMERA_HELD) {
                sourceFlags |= light.emitterShape().flags;
            }
            if (adaptiveLocalShadows && light.shadowSourceClass() == LocalShadowSourceClass.STATIC_CACHE) {
                sourceFlags |= STATIC_SHADOW_SOURCE_FLAG;
                if (observeHalfDensity) {
                    double x=light.x()-camera.x(),y=light.y()-camera.y(),z=light.z()-camera.z();
                    if (x*x+y*y+z*z <= 16.0*16.0 && light.intensity()>0.0f) halfStaticNearby++;
                }
            }
            putInt(packet, base + 40, sourceFlags);
            putInt(packet, base + 44, generationLow);
        }
        if (HalfDiffuseRenderer.ENABLED) HalfDiffuseRenderer.observeDensity(frame.submitIndex(),halfStaticNearby);
        return new FrameUpload(packet, lightCount, byteSize, productionDispatchCount(lightCount));
    }

    static float directRadius(float radius, boolean lava, boolean nether) {
        return lava && nether ? Math.min(14.0f, radius) : radius;
    }

    static float lavaIntensity(float source, boolean nether) {
        // A single level-15 cell contributes 3.15. Roll off only the extra energy from
        // merging many cells. Keep more of the luminous pool in ordinary caves.
        float excess = Math.max(source - 3.15f, 0.0f);
        float knee = nether ? 18.0f : 24.0f;
        return Math.min(source, 3.15f) + knee * excess / (knee + excess);
    }

    private static boolean adaptiveLocalShadows(final FrameState frame) {
        if (!AdaptiveLocalLighting.shadowsRequested() || frame.lightingPreset() == LightingPreset.ULTRA) {
            return false;
        }
        return AdaptiveLocalLighting.eligible(RendererConfig.load());
    }

    static int productionDispatchCount(final int lightCount) {
        if (lightCount < 0) {
            throw new IllegalArgumentException("Light count must be non-negative");
        }
        return lightCount == 0 ? 1 : 6;
    }

    int uploadAndBuild(final MTLCommandBuffer commandBuffer, final FrameUpload upload) {
        ensureOpen();
        return commandBuffer.encodeAdvancedLighting(this.context, upload.packet());
    }

    int readLastCompletedStats() {
        ensureOpen();
        this.completedStats.fill((byte) 0);
        return MetalNativeBridge.metallum_lighting_last_completed_stats_v1(
                this.context,
                this.completedStats
        );
    }

    @Override
    public void close() {
        if (MetalNativeBridge.isNullHandle(this.context)) {
            return;
        }
        MetalNativeBridge.metallum_lighting_release_context_v1(this.context);
        this.context = MemorySegment.NULL;
        this.arena.close();
    }

    private static void requireLayout(final MemorySegment layout) {
        int[] expected = {
                AdvancedLightingBindingAbi.VERSION,
                NATIVE_LAYOUT_BYTES,
                AdvancedLightingLayout.UPLOAD_HEADER_BYTES,
                AdvancedLightingLayout.GPU_LIGHT_STRIDE,
                AdvancedLightingLayout.LIGHTING_PARAMS_BYTES,
                AdvancedLightingLayout.CLUSTER_HEADER_STRIDE,
                AdvancedLightingLayout.CLUSTER_SCRATCH_STRIDE,
                AdvancedLightingLayout.LIGHT_INDEX_STRIDE,
                AdvancedLightingLayout.STATISTICS_BYTES,
                AdvancedLightingLayout.UPLOAD_RING_SLOTS,
                AdvancedLightingLayout.TILE_SIZE,
                AdvancedLightingLayout.DEPTH_SLICES,
                AdvancedLightingLayout.MAX_LIGHTS_PER_CLUSTER,
                AdvancedLightingBindingAbi.PARAMS_VIEW_ROTATION_OFFSET,
                AdvancedLightingBindingAbi.PARAMS_PROJECTION_OFFSET,
                AdvancedLightingBindingAbi.PARAMS_GRID_AND_LIGHT_COUNT_OFFSET,
                AdvancedLightingBindingAbi.PARAMS_EXTENT_AND_CLUSTER_CAP_OFFSET,
                AdvancedLightingBindingAbi.PARAMS_DEPTH_OFFSET,
                AdvancedLightingBindingAbi.PARAMS_FRAME_ID_AND_GENERATION_OFFSET,
                AdvancedLightingBindingAbi.PARAMS_CAPACITIES_AND_FLAGS_OFFSET,
                AdvancedLightingBindingAbi.PARAMS_RESERVED0_OFFSET,
                AdvancedLightingBindingAbi.PARAMS_RESERVED1_OFFSET,
                AdvancedLightingBindingAbi.PARAMS_RESERVED2_OFFSET,
                AdvancedLightingBindingAbi.PARAMS_SLOT,
                AdvancedLightingBindingAbi.LIGHTS_SLOT,
                AdvancedLightingBindingAbi.CLUSTER_HEADERS_SLOT,
                AdvancedLightingBindingAbi.CLUSTER_INDICES_SLOT,
                AdvancedLightingLayout.NATIVE_BUFFER_GUARD_BYTES
        };
        for (int index = 0; index < expected.length; index++) {
            int actual = layout.get(LE_INT, (long) index * Integer.BYTES);
            if (actual != expected[index]) {
                throw new IllegalStateException(
                        "Native Advanced lighting layout mismatch at word " + index
                                + ": expected " + expected[index] + ", got " + actual
                );
            }
        }
    }

    private static void requireBuffer(
            final MemorySegment context,
            final int kind,
            final long expectedBytes,
            final String name
    ) {
        MemorySegment handle = buffer(context, kind);
        requireHandle(handle, name);
        long actualBytes = MetalNativeBridge.metallum_lighting_context_buffer_bytes_v1(
                context,
                kind
        );
        if (actualBytes != expectedBytes) {
            throw new IllegalStateException(
                    "Native " + name + " size mismatch: expected " + expectedBytes
                            + ", got " + actualBytes
            );
        }
    }

    private static MemorySegment buffer(final MemorySegment context, final int kind) {
        return MetalNativeBridge.metallum_lighting_context_buffer_v1(context, kind);
    }

    private static void requireHandle(final MemorySegment handle, final String name) {
        if (MetalNativeBridge.isNullHandle(handle)) {
            throw new IllegalStateException("Native " + name + " buffer is unavailable");
        }
    }

    private static float relative(final double value, final double camera, final String name) {
        float result = (float) (value - camera);
        if (!Float.isFinite(result)) {
            throw new IllegalArgumentException(name + " is outside the GPU coordinate range");
        }
        return result;
    }

    private static void putInt(final MemorySegment packet, final long offset, final int value) {
        packet.set(LE_INT, offset, value);
    }

    private static void putLong(final MemorySegment packet, final long offset, final long value) {
        packet.set(LE_LONG, offset, value);
    }

    private static void putFloat(final MemorySegment packet, final long offset, final float value) {
        packet.set(LE_FLOAT, offset, value);
    }

    private void ensureOpen() {
        if (MetalNativeBridge.isNullHandle(this.context)) {
            throw new IllegalStateException("Advanced lighting resources are closed");
        }
    }
}
