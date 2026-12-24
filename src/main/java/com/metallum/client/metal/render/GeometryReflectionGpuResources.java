package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.lighting.reflection.geometry.*;
import com.metallum.client.metal.render.GeometryReflectionDynamicModelGpu.ResolvedArraySource;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.mtl.MTLRenderCommandEncoder;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import java.nio.ByteBuffer;
import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.OptionalDouble;

/** Persistent replacement buffers. A retired slot becomes writable only after GPU consumers finish. */
final class GeometryReflectionGpuResources implements AutoCloseable {
    static final int BUFFER_SLOT = 11;
    private static final boolean UPLOAD_DIAGNOSTICS = Boolean.getBoolean("metallum.geometryReflection.uploadDiagnostics");
    private int uploadDiagnosticCount;
    private static final boolean BIND_RECEIPT_ENABLED = "1".equals(System.getenv("METALLUM_GEOMETRY_DIAGNOSTIC"))
            && ("status-reasons".equals(System.getProperty("metallum.geometry_reflection_debug", "off"))
                    || "receipts".equals(System.getProperty("metallum.geometry_reflection_debug", "off")));
    private static final long BIND_RECEIPT_INTERVAL_NANOS = 250_000_000L;
    private static final class BindReceipt {
        private boolean initialized, valid, certified;
        private int selectedSlot, packetOriginX, packetOriginY, packetOriginZ;
        private int targetOriginX, targetOriginY, targetOriginZ, presentedOriginX, presentedOriginY, presentedOriginZ;
        private long requestedGeneration, packetGeneration, presentedGeneration, hardFloor;
        private long acknowledgedAgeNanos, staleAgeNanos, transitionRevision;
        private String reason = "", transitionReason = "", hardInvalidationReason = "none";
        private long hardInvalidationRevision = -1L;
        boolean sameTransition(boolean valid, int selectedSlot, String reason, long requestedGeneration,
                long packetGeneration, long presentedGeneration, long hardFloor,
                int packetOriginX, int packetOriginY, int packetOriginZ,
                int targetOriginX, int targetOriginY, int targetOriginZ,
                int presentedOriginX, int presentedOriginY, int presentedOriginZ,
                boolean certified, long transitionRevision, String transitionReason,
                String hardInvalidationReason, long hardInvalidationRevision) {
            return initialized && this.valid == valid && this.selectedSlot == selectedSlot
                    && same(this.reason, reason) && this.requestedGeneration == requestedGeneration
                    && this.packetGeneration == packetGeneration && this.presentedGeneration == presentedGeneration
                    && this.hardFloor == hardFloor && this.packetOriginX == packetOriginX
                    && this.packetOriginY == packetOriginY && this.packetOriginZ == packetOriginZ
                    && this.targetOriginX == targetOriginX && this.targetOriginY == targetOriginY
                    && this.targetOriginZ == targetOriginZ && this.presentedOriginX == presentedOriginX
                    && this.presentedOriginY == presentedOriginY && this.presentedOriginZ == presentedOriginZ
                    && this.certified == certified && this.transitionRevision == transitionRevision
                    && same(this.transitionReason, transitionReason)
                    && same(this.hardInvalidationReason, hardInvalidationReason)
                    && this.hardInvalidationRevision == hardInvalidationRevision;
        }
        void set(boolean valid, int selectedSlot, String reason, long requestedGeneration,
                long packetGeneration, long presentedGeneration, long hardFloor,
                int packetOriginX, int packetOriginY, int packetOriginZ,
                int targetOriginX, int targetOriginY, int targetOriginZ,
                int presentedOriginX, int presentedOriginY, int presentedOriginZ,
                long acknowledgedAgeNanos, long staleAgeNanos, boolean certified,
                long transitionRevision, String transitionReason,
                String hardInvalidationReason, long hardInvalidationRevision) {
            initialized = true; this.valid = valid; this.selectedSlot = selectedSlot; this.reason = reason;
            this.requestedGeneration = requestedGeneration; this.packetGeneration = packetGeneration;
            this.presentedGeneration = presentedGeneration; this.hardFloor = hardFloor;
            this.packetOriginX = packetOriginX; this.packetOriginY = packetOriginY; this.packetOriginZ = packetOriginZ;
            this.targetOriginX = targetOriginX; this.targetOriginY = targetOriginY; this.targetOriginZ = targetOriginZ;
            this.presentedOriginX = presentedOriginX; this.presentedOriginY = presentedOriginY;
            this.presentedOriginZ = presentedOriginZ; this.acknowledgedAgeNanos = acknowledgedAgeNanos;
            this.staleAgeNanos = staleAgeNanos; this.certified = certified;
            this.transitionRevision = transitionRevision; this.transitionReason = transitionReason;
            this.hardInvalidationReason = hardInvalidationReason;
            this.hardInvalidationRevision = hardInvalidationRevision;
        }
        void copyFrom(BindReceipt other) {
            set(other.valid, other.selectedSlot, other.reason, other.requestedGeneration, other.packetGeneration,
                    other.presentedGeneration, other.hardFloor, other.packetOriginX, other.packetOriginY,
                    other.packetOriginZ, other.targetOriginX, other.targetOriginY, other.targetOriginZ,
                    other.presentedOriginX, other.presentedOriginY, other.presentedOriginZ,
                    other.acknowledgedAgeNanos, other.staleAgeNanos, other.certified,
                    other.transitionRevision, other.transitionReason,
                    other.hardInvalidationReason, other.hardInvalidationRevision);
        }
        void updateAges(long acknowledgedAgeNanos, long staleAgeNanos) {
            this.acknowledgedAgeNanos = acknowledgedAgeNanos; this.staleAgeNanos = staleAgeNanos;
        }
        private static boolean same(String left, String right) {
            return left == right || (left != null && left.equals(right));
        }
        String format() {
            return "valid=" + valid + " selected_slot=" + (selectedSlot < 0 ? "disabled" : "active:" + selectedSlot)
                    + " predicate_reason=" + reason + " requested_generation=" + requestedGeneration
                    + " packet_generation=" + packetGeneration + " presented_generation=" + presentedGeneration
                    + " hard_floor=" + hardFloor + " packet_origin=" + origin(packetOriginX, packetOriginY, packetOriginZ)
                    + " target_origin=" + origin(targetOriginX, targetOriginY, targetOriginZ)
                    + " presented_origin=" + origin(presentedOriginX, presentedOriginY, presentedOriginZ)
                    + " ack_age_ms=" + ageMs(acknowledgedAgeNanos) + " stale_age_ms=" + ageMs(staleAgeNanos)
                    + " certified=" + certified + " transition_revision=" + transitionRevision
                    + " transition_reason=" + transitionReason
                    + " hard_invalidation_reason=" + hardInvalidationReason
                    + " hard_invalidation_revision=" + hardInvalidationRevision;
        }
        private static String origin(int x, int y, int z) { return x + "," + y + "," + z; }
        private static long ageMs(long nanos) { return nanos < 0 ? -1 : nanos / 1_000_000L; }
    }
    private final MetalDevice device;
    private GeometryReflectionPagedTerrainGpu pagedTerrain;
    private boolean pagedReady;
    private GeometryReflectionImageLedger imageLedger;
    private final MemorySegment[] buffers = new MemorySegment[3];
    private final MemorySegment[] contents = new MemorySegment[3];
    private final String[] modelTextureIds = new String[3];
    private final BoundMaterial[] boundMaterials = new BoundMaterial[3];
    @SuppressWarnings("unchecked")
    private final List<GeometryReflectionEntityTextureArray.Material>[] modelArrayMaterials =
            (List<GeometryReflectionEntityTextureArray.Material>[]) new List<?>[3];
    private MetalGpuTexture entityTextureArray;
    private MetalGpuSampler entityTextureArraySampler;
    private List<GeometryReflectionEntityTextureArray.Material> uploadedArrayMaterials = List.of();
    private List<GeometryReflectionEntityTextureArray.Material> rejectedArrayMaterials = List.of();
    private MetalGpuSampler transparentArraySampler;
    /** Token per allocated slot; tokens never retain the CPU-side packed packet. */
    private final Object[] backingIdentities = new Object[3];
    private final GeometryReflectionGuardSlotPool geometrySlots =
            new GeometryReflectionGuardSlotPool(buffers.length);
    private GeometryReflectionDynamicModelGpu dynamicModels;
    private long lastModelBindingReceiptFrame = -1;
    private long lastModelBindingReceiptSubmit = -1;
    private MemorySegment disabled;
    private final MemorySegment[] modelGuardHeaders =
            new MemorySegment[GeometryReflectionRegionalProtection.SUPPRESS_ALL_MODELS + 1];
    private int current = -1;
    private long currentGeneration = -1, boundSubmit = -1;
    // Track view publication without retaining its potentially very large packed CPU packet.
    private GeometryReflectionPacketView currentPacketView;
    private int currentOriginX = -1, currentOriginY = -1, currentOriginZ = -1;
    private long lastTransitionTelemetryRevision = Long.MIN_VALUE;
    private final GeometryReflectionScene.PresentationValidity bindValidity = new GeometryReflectionScene.PresentationValidity();
    private final BindReceipt observedBindReceipt = new BindReceipt(), pendingBindReceipt = new BindReceipt();
    private boolean hasPendingBindReceipt;
    private long lastBindReceiptNanos = Long.MIN_VALUE;
    private boolean closed;
    private final GeometryReflectionGuardSlotPool guardSlots =
            new GeometryReflectionGuardSlotPool(MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT + 1);
    private final MemorySegment[] guardBuffers = new MemorySegment[guardSlots.slotCount()];
    private final MemorySegment[] guardContents = new MemorySegment[guardSlots.slotCount()];
    private int currentGuard=-1;
    private GeometryReflectionRegionalProtection currentGuardPlan;
    private int currentModelSuppressionMask;
    private int regionalGuardHighWater, regionalKnownHighWater;
    private long regionalAckCount, regionalGuardBytesCopied, regionalSlotExhaustionCount, regionalDisableCount;
    private long lastExhaustionSubmit=Long.MIN_VALUE, lastRegionalStateReceipt=Long.MIN_VALUE;
    private boolean previousRegionalBinding, regionalBindingObserved;
    private boolean lastSuppressionReceiptValid;
    private int lastSuppressionReceiptMask;
    private String regionalFailure="NONE";
    private static final int INVALID_SOURCE_AUTHORITY = 0;
    private static final int INVALID_GUARD_SLOTS = 1;
    private static final int INVALID_GUARD_UNSUPPORTED = 2;
    private static final int INVALID_GUARD_ACK_RACE = 3;
    private static final int INVALID_HARD_FENCE = 4;
    private static final int INVALID_NO_PACKET_OR_DEVICE = 5;
    private static final int INVALID_OTHER = 6;
    private static final int INVALID_REASON_COUNT = 7;
    private final long[] reflectionInvalidByReason = new long[INVALID_REASON_COUNT];
    private final long[] reflectionInvalidFramesByReason = new long[INVALID_REASON_COUNT];
    private long reflectionBindAttempts, reflectionValidBindAttempts, reflectionDisabledBindAttempts;
    private long reflectionFramesWithAnyDisabled, reflectionFramesAllAttemptedDisabled;
    private long reflectionFramesWithoutCoveringDraw;
    private long reflectionConsecutiveDisabledFrames, reflectionLongestDisabledFrames;
    private long reflectionConsecutiveAllDisabledFrames, reflectionLongestAllDisabledFrames;
    private long currentReflectionFrameId = Long.MIN_VALUE, currentReflectionFrameLastSubmit = Long.MIN_VALUE;
    private int currentReflectionFrameAttempts, currentReflectionFrameValid, currentReflectionFrameDisabled;
    private int currentReflectionFrameInvalidReasonMask;
    private boolean currentReflectionFrameIdFromRenderer;


    GeometryReflectionGpuResources(MetalDevice device) {
        this.device = device;
        try {
            if (GeometryReflectionTraceDiagnostic.ENABLED) imageLedger = new GeometryReflectionImageLedger(device);
            disabled = allocate(GeometryReflectionBvh.HEADER_VECTORS * 16L);
            MetalNativeBridge.metallum_get_buffer_contents(disabled).reinterpret(GeometryReflectionBvh.HEADER_VECTORS * 16L).fill((byte)0);
            modelGuardHeaders[0] = disabled;
            for (int mask = 1; mask < modelGuardHeaders.length; mask++) {
                MemorySegment header = allocate(GeometryReflectionBvh.HEADER_VECTORS * 16L);
                modelGuardHeaders[mask] = header;
                var contents = MetalNativeBridge.metallum_get_buffer_contents(header)
                        .reinterpret(GeometryReflectionBvh.HEADER_VECTORS * 16L);
                contents.fill((byte) 0);
                contents.set(java.lang.foreign.ValueLayout.JAVA_FLOAT,
                        GeometryReflectionRegionalProtection.MODEL_MASK_BYTE_OFFSET, mask);
            }
            long capacity = GeometryReflectionBvh.MAX_FLOATS * 4L;
            if (GeometryReflectionRuntime.pagedTerrainEnabled()) {
                pagedTerrain = new GeometryReflectionPagedTerrainGpu(device);
            } else {
                for (int i = 0; i < buffers.length; i++) {
                    buffers[i] = allocate(capacity);
                    contents[i] = MetalNativeBridge.metallum_get_buffer_contents(buffers[i]).reinterpret(capacity);
                    contents[i].fill((byte)0);
                }
            }
            if (GeometryReflectionDynamicModels.active()) {
                dynamicModels = new GeometryReflectionDynamicModelGpu(device);
            }
            if (pagedTerrain == null) {
                for(int i=0;i<guardBuffers.length;i++) {
                    long bytes=GeometryReflectionRegionalProtection.MAX_FLOATS*4L;
                    guardBuffers[i]=allocate(bytes);
                    guardContents[i]=MetalNativeBridge.metallum_get_buffer_contents(guardBuffers[i]).reinterpret(bytes);
                    guardContents[i].fill((byte)0);
                }
            }
            Metallum.LOGGER.info("GEOMETRY_REFLECTION_ADMISSION profile={} terrain_plus_closed_regular_chest=true extent={}x{}x{}_blocks max_ray_distance={} near_sharp_guarantee={} triangles_cap={} paged={} cell_grid={} gpu_bytes={} buffer_slot={} waits=0 readback=0 SSR_hybrid=false",
                    GeometryReflectionRuntime.profileMode(), GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS * GeometryReflectionRangeConfig.SECTION_BLOCKS,
                    GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS * GeometryReflectionRangeConfig.SECTION_BLOCKS,
                    GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS * GeometryReflectionRangeConfig.SECTION_BLOCKS,
                    GeometryReflectionRangeConfig.MAX_DISTANCE_BLOCKS, GeometryReflectionRangeConfig.NEAR_SHARP_BLOCKS,
                    GeometryReflectionBvh.MAX_TRIANGLES, pagedTerrain != null, GeometryReflectionRuntime.cellLookupEnabled(),
                    (pagedTerrain == null ? capacity * buffers.length : pagedTerrain.capacityBytes())
                            + GeometryReflectionBvh.HEADER_VECTORS * 16L, BUFFER_SLOT);
        } catch (RuntimeException failure) { close(); throw failure; }
    }
    private MemorySegment allocate(long bytes) {
        MemorySegment buffer = MetalNativeBridge.metallum_create_buffer(device.metalDeviceHandle(), bytes, 0L);
        if (MetalNativeBridge.isNullHandle(buffer)) throw new IllegalStateException("geometry reflection buffer allocation failed");
        return buffer;
    }
    private net.minecraft.client.renderer.texture.TextureAtlas resolveBorrowedAtlas() {
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        if(!GeometryReflectionRuntime.active())ChestReflectionSources.clearIfInitialized();
        // Existing atlas resources are borrowed, never created or closed by this feature.
        net.minecraft.client.renderer.texture.TextureAtlas chestAtlas;
        try { chestAtlas=net.minecraft.client.Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(net.minecraft.data.AtlasIds.CHESTS); }
        catch(IllegalArgumentException unavailable){chestAtlas=null;}
        boolean atlasValid=chestAtlas!=null&&chestAtlas.getTextureView()!=null&&!chestAtlas.getTextureView().isClosed()
                &&chestAtlas.getTextureView().texture()!=null&&!chestAtlas.getTextureView().texture().isClosed()
                &&chestAtlas.getSampler() instanceof MetalGpuSampler sampler&&!sampler.isClosed();
        scene.chestAtlasAvailable(atlasValid);
        if(!atlasValid) {
            chestAtlas=net.minecraft.client.Minecraft.getInstance().getAtlasManager().getAtlasOrThrow(net.minecraft.data.AtlasIds.BLOCKS);
        }
        if(chestAtlas.getTextureView()==null||chestAtlas.getTextureView().isClosed()
                ||chestAtlas.getTextureView().texture()==null||chestAtlas.getTextureView().texture().isClosed()
                ||!(chestAtlas.getSampler() instanceof MetalGpuSampler fallbackSampler)||fallbackSampler.isClosed())
            throw new IllegalStateException("no valid borrowed chest/fallback atlas for external slot5");
        return chestAtlas;
    }

    private void prepareForSubmit(MetalCommandEncoder commands) {
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        if (pagedTerrain != null) {
            preparePagedTerrain(commands, scene);
            return;
        }
        long submit = commands.currentSubmitIndex();
        // One replacement per submit; every opaque/translucent draw sees one immutable scene.
        if (boundSubmit != submit) {
            boundSubmit = submit;
            GeometryReflectionScene.Snapshot next = scene.uploadable();
            GeometryReflectionScene.GuardedPublication guarded = next == null ? scene.guardedUploadable() : null;
            if (guarded != null) next = guarded.snapshot();
            if (next != null && next.packetView() != currentPacketView) {
                geometrySlots.advanceCompleted(commands.completedSubmitIndex());
                int free = geometrySlots.findWritableSlot(current);
                if (free >= 0) {
                    int stagedGuard = -1;
                    if (guarded != null && guarded.guard().guardCount() > 0) {
                        guardSlots.advanceCompleted(commands.completedSubmitIndex());
                        stagedGuard = guardSlots.findWritableSlot(currentGuard);
                        if (stagedGuard < 0) return; // Keep the old geometry and guard pair.
                        guarded.guard().copyTo(guardContents[stagedGuard]);
                        guardContents[stagedGuard].set(java.lang.foreign.ValueLayout.JAVA_FLOAT,
                                GeometryReflectionRegionalProtection.MODEL_MASK_BYTE_OFFSET, guarded.modelSuppressionMask());
                    }
                    boolean metadataOnly = backingIdentities[free] == next.geometryIdentity();
                    if (metadataOnly) next.copyMetadataTo(contents[free]);
                    else {
                        next.copyPackedTo(contents[free]);
                        backingIdentities[free] = next.geometryIdentity();
                    }
                    // A world/atlas/mode/edit barrier arriving during the copy rejects it. This slot
                    // was never submitted, remains writable, and the prior presentation stays intact.
                    synchronized (scene) {
                        if (!(guarded == null ? scene.acknowledgePresentation(next)
                                : scene.acknowledgeGuardedPublication(guarded))) return;
                        int retiredGuard = currentGuard;
                        if (stagedGuard >= 0) guardSlots.publish(stagedGuard);
                        currentGuard = stagedGuard;
                        currentGuardPlan = guarded == null ? null : guarded.guard();
                        currentModelSuppressionMask = guarded == null ? 0 : guarded.modelSuppressionMask();
                        if (retiredGuard >= 0) guardSlots.retire(retiredGuard);
                        // The borrowed direct material belongs to this immutable BVH slot;
                        // a later publication uses a different free slot until prior submits retire.
                        modelTextureIds[free] = next.modelTextureId();
                        boundMaterials[free] = null;
                        modelArrayMaterials[free] = next.modelMaterials();
                        geometrySlots.publish(free);
                        int retired = current;
                        current = free; currentGeneration = next.generation();
                        currentPacketView = next.packetView();
                        currentOriginX = next.storageOriginX();
                        currentOriginY = next.storageOriginY();
                        currentOriginZ = next.storageOriginZ();
                        if (retired >= 0) geometrySlots.retire(retired);
                    }
                    long uploadBytes = metadataOnly
                            ? (long)(1 + GeometryReflectionRangeConfig.COVERAGE_CELLS) * Float.BYTES
                            : next.packedByteLength();
                    Metallum.LOGGER.debug("GEOMETRY_REFLECTION_PUBLISH generation={} upload_bytes={} upload_mode={} queued_ms={}", currentGeneration,
                            uploadBytes, metadataOnly ? "metadata_only" : "full_packet",
                            (System.nanoTime() - next.queuedNanos()) / 1.0e6);
                    if (next.overlapRebase()) {
                        Metallum.LOGGER.info("GEOMETRY_REFLECTION_OVERLAP_REBASE generation={} from_origin_sections={},{},{} to_origin_sections={},{},{} overlap_cells={} known_cells={} masked_overlap_cells={} upload_bytes={} status=ACKED",
                                currentGeneration, next.rebasedFromX(), next.rebasedFromY(), next.rebasedFromZ(),
                                next.targetOriginX(), next.targetOriginY(), next.targetOriginZ(),
                                next.rebaseOverlapCells(), next.knownCellCount(), next.rebaseMaskedOverlapCells(),
                                uploadBytes);
                    }
                    if (GeometryReflectionRuntime.profileMode() != GeometryReflectionRuntime.ProfileMode.OFF) {
                        var proxyStats = next.farVoxelProxyStats();
                        Metallum.LOGGER.info("GEOMETRY_REFLECTION_PUBLISH generation={} coverage_known={} coverage_cells={} known_mask_sha256={} source_geometry_sha256={} source_triangles={} output_triangles={} coarsened_quads={} merged_quads={} far_proxy_enabled={} far_proxy_source_quads={} far_proxy_solid_quads={} far_proxy_other_pass_quads={} far_proxy_cutout_quads={} far_proxy_overlay_quads={} far_proxy_chest_quads={} far_proxy_entity_quads={} far_proxy_unknown_quads={} far_proxy_unsafe_flag_quads={} far_proxy_dist_lt46_quads={} far_proxy_dist_46_62_quads={} far_proxy_dist_ge62_quads={} far_proxy_guard_rejected_quads={} far_proxy_eligible_quads={} far_proxy_cell_compatibility_veto_quads={} far_proxy_cells={} far_proxy_source_triangles={} far_proxy_output_triangles={} near_sharp_blocks={} ray_distance_cap_blocks={} coverage_half_xz_sections={} coverage_half_y_sections={} profile={} status=READY",
                                currentGeneration, next.knownCellCount(), GeometryReflectionRangeConfig.COVERAGE_CELLS,
                                next.knownMaskSha256(), next.sourceGeometrySha256(), next.sourceTriangles(), next.outputTriangles(),
                                next.coarsenedQuads(), next.mergedQuads(), GeometryReflectionFarVoxelProxy.ENABLED,
                                proxyStats.sourceQuads(), proxyStats.solidPassQuads(), proxyStats.otherPassQuads(),
                                proxyStats.cutoutQuads(), proxyStats.overlayQuads(), proxyStats.chestQuads(),
                                proxyStats.entityQuads(), proxyStats.unknownQuads(), proxyStats.unsafeFlagQuads(),
                                proxyStats.distanceNearQuads(), proxyStats.distanceTransitionQuads(), proxyStats.distanceFarQuads(),
                                proxyStats.guardRejectedQuads(), proxyStats.proxyEligibleQuads(),
                                proxyStats.cellCompatibilityVetoQuads(), proxyStats.proxiedCells(),
                                proxyStats.proxiedSourceTriangles(), proxyStats.proxyTriangles(),
                                (int)GeometryReflectionRangeConfig.NEAR_SHARP_BLOCKS,
                                (int)GeometryReflectionRangeConfig.MAX_DISTANCE_BLOCKS, GeometryReflectionRangeConfig.HALF_XZ_SECTIONS,
                                GeometryReflectionRangeConfig.HALF_Y_SECTIONS, GeometryReflectionRuntime.profileMode());
                    }
                }
            }
        }
    }

    private void preparePagedTerrain(MetalCommandEncoder commands, GeometryReflectionScene scene) {
        var frame = GeometryReflectionRuntime.active() ? scene.terrainPageFrame() : null;
        if (frame != null && frame.worldIdentity() != net.minecraft.client.Minecraft.getInstance().level) frame = null;
        if (frame != null) {
            // Refresh the borrowed atlas before selecting the directory and preparing the models.
            // Availability changes can revoke chest pages in the source frame.
            resolveBorrowedAtlas();
            frame = scene.terrainPageFrame();
        }
        var rendererFrame = device.frameStateTracker().previous();
        long sourceFrameId = rendererFrame == null ? commands.currentSubmitIndex() : rendererFrame.frameId();
        pagedReady = !closed && pagedTerrain.prepare(frame, sourceFrameId, commands.completedSubmitIndex());
        if (pagedReady) {
            currentGeneration = pagedTerrain.revision();
            currentOriginX = frame.originX();
            currentOriginY = frame.originY();
            currentOriginZ = frame.originZ();
        }
    }

    /** Opt-in lab prepass. Captures ACTUAL GPU publication and borrowed chest/fallback atlas before
     * a covering MRT pass. This is only the geometry/chest half of authority: the caller must
     * independently pin actual block/voxel bindings, uniforms, world mode and raster mapping.
     * A captured Java handle does not replace native retention under ordinary deferred destruction.
     */
    CapturedSource prepareForSignedMetalLab(MetalCommandEncoder commands) {
        if (!com.metallum.client.metal.render.bridge.SignedMetalLabNative.requested() || closed
                || pagedTerrain != null) return null;
        var atlas = resolveBorrowedAtlas();
        prepareForSubmit(commands);
        if (GeometryReflectionDynamicModels.active()
                && !GeometryReflectionModelCapture.snapshot().sources().isEmpty()) return null;
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        synchronized (scene) {
            if (!prepareRegionalProtection(commands, scene) || currentModelSuppressionMask != 0)
                return null; // The laboratory authority path does not consume the suppression header.
            if (current < 0 || currentGeneration <= 0
                    || !GeometryReflectionScene.global().presentationValid(currentGeneration)) return null;
            return new CapturedSource(commands.currentSubmitIndex(), currentGeneration, buffers[current],
                    (MetalGpuTextureView) atlas.getTextureView(), (MetalGpuSampler) atlas.getSampler(),
                    device.rendererGenerationIdForPresentation(),currentGuardPlan);
        }
    }

    /** Recheck at EVERY covering draw and seal. CPU latest scene generation is intentionally absent:
     * camera recenter may retain a valid older immutable GPU presentation. Atlas reload, hard edit,
     * mode/world/device invalidation or another submit revokes this capture.
     */
    boolean hasCapturedSource(CapturedSource source, MetalCommandEncoder commands) {
        if (source == null || closed || current < 0
                || source.submit() != commands.currentSubmitIndex() || boundSubmit != source.submit()
                || source.generation() != currentGeneration
                || source.rendererGeneration() != device.rendererGenerationIdForPresentation()
                || source.regionalProtection()!=currentGuardPlan || currentModelSuppressionMask != 0
                || GeometryReflectionScene.global().presentedModelSuppressionMask(currentGeneration) != 0
                || (GeometryReflectionDynamicModels.active()
                        && !GeometryReflectionModelCapture.snapshot().sources().isEmpty())
                || !MetalPipelineSupport.sameHandle(source.buffer(), buffers[current])
                || source.atlasView().isClosed() || source.atlasSampler().isClosed()) return false;
        var atlas = resolveBorrowedAtlas();
        return atlas.getTextureView() == source.atlasView() && atlas.getSampler() == source.atlasSampler()
                && GeometryReflectionScene.global().presentationValid(currentGeneration);
    }

    void noteCapturedSourceUse(CapturedSource source, MetalCommandEncoder commands) {
        long submit = commands.currentSubmitIndex();
        if (source == null || source.submit() != submit || source.generation() != currentGeneration
                || source.regionalProtection() != currentGuardPlan) return;
        geometrySlots.noteUse(current, submit);
        if (currentGuard >= 0) guardSlots.noteUse(currentGuard, submit);
    }

    record CapturedSource(long submit, long generation, MemorySegment buffer,
                          MetalGpuTextureView atlasView, MetalGpuSampler atlasSampler,
                          long rendererGeneration,GeometryReflectionRegionalProtection regionalProtection) {}

    void bind(MTLRenderCommandEncoder encoder, MetalCommandEncoder commands) {
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        if (pagedTerrain != null) {
            bindPagedTerrain(encoder, commands, scene);
            return;
        }
        prepareForSubmit(commands);
        boolean dynamic = GeometryReflectionDynamicModels.active() && GeometryReflectionRuntime.active();
        var models = dynamic ? GeometryReflectionModelCapture.snapshot() : null;
        boolean modelPrepared = models != null && modelSnapshotPrepared(models);
        var material = GeometryReflectionModelCapture.entityTextureArrayEnabled()
                ? resolveChestAtlasBinding() : resolveBoundMaterial();
        encoder.setTextureAndSampler(material.view().nativeHandle(), material.sampler().nativeHandle(),
                ChestReflectionBindingAbi.TEXTURE_SLOT, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
        synchronized (scene) {
            // The small guard slot is published BEFORE any covering draw. Old geometry stays immutable.
            boolean regionalValid=prepareRegionalProtection(commands,scene);
            if (regionalValid && currentGuard >= 0) {
                guardSlots.noteUse(currentGuard, commands.currentSubmitIndex());
            }
            encoder.setBuffer(regionalValid && currentGuard >= 0 ? guardBuffers[currentGuard]
                    : regionalValid ? modelGuardHeaders[currentModelSuppressionMask] : disabled,0,
                    GeometryReflectionRegionalProtection.BUFFER_SLOT,MetalCompiledRenderPipeline.STAGE_FRAGMENT);
            if (!closed && current >= 0) {
                scene.presentationValidity(currentGeneration, bindValidity);
            } else {
                scene.presentationContext(current < 0 ? -1 : currentGeneration,
                        closed ? "device-closed" : "no-current-packet", bindValidity);
            }
            boolean valid = regionalValid && bindValidity.valid() && material.valid();
            boolean modelValid = valid && modelPrepared && dynamicModels.ready();
            boolean modelArrayBound = modelValid && dynamicModels.layerMask() != 0;
            long submit = commands.currentSubmitIndex();
            if (valid) geometrySlots.noteUse(current, submit);
            bindModels(encoder, material, modelValid, modelArrayBound, submit);
            var rendererFrame = device.frameStateTracker().previous();
            boolean hasRendererFrameId = rendererFrame != null;
            long frameId = hasRendererFrameId ? rendererFrame.frameId() : commands.currentSubmitIndex();
            recordReflectionBinding(frameId, hasRendererFrameId, commands.currentSubmitIndex(), valid,
                    valid ? 0 : invalidReasonMask(regionalFailure, bindValidity.reason()));
            recordRegionalState(scene,valid);
            encoder.setBuffer(valid ? buffers[current] : disabled, 0, BUFFER_SLOT, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
            if (imageLedger != null) imageLedger.bind(encoder, commands, valid, currentGeneration,
                    bindValidity.requestedGeneration(), currentOriginX, currentOriginY, currentOriginZ,
                    bindValidity.targetOriginX(), bindValidity.targetOriginY(), bindValidity.targetOriginZ(),
                    currentGuardPlan == null ? 0 : currentGuardPlan.guardCount(), bindValidity.reason());
            if (BIND_RECEIPT_ENABLED) {
                recordBindReceipt(valid);
                if (models != null) recordDynamicModelBinding(models, submit, valid, modelPrepared, modelValid);
                if (!lastSuppressionReceiptValid || lastSuppressionReceiptMask != currentModelSuppressionMask) {
                    Metallum.LOGGER.info("GEOMETRY_REFLECTION_MODEL_SUPPRESSION mask={} generation={} valid={}",
                            currentModelSuppressionMask, currentGeneration, valid);
                    lastSuppressionReceiptMask = currentModelSuppressionMask;
                    lastSuppressionReceiptValid = true;
                }
            }
            long transitionRevision = scene.transitionRevision();
            if (transitionRevision != lastTransitionTelemetryRevision) {
                lastTransitionTelemetryRevision = transitionRevision;
                Metallum.LOGGER.debug("GEOMETRY_REFLECTION_TRANSITION {} bound_valid={}",
                        scene.transitionTelemetry(), valid);
            }
        }
    }

    private void bindPagedTerrain(MTLRenderCommandEncoder encoder, MetalCommandEncoder commands,
            GeometryReflectionScene scene) {
        var material = resolveChestAtlasBinding();
        encoder.setTextureAndSampler(material.view().nativeHandle(), material.sampler().nativeHandle(),
                ChestReflectionBindingAbi.TEXTURE_SLOT, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
        boolean valid = pagedReady && pagedTerrain.matches(scene.terrainPageFrame(),
                net.minecraft.client.Minecraft.getInstance().level);
        var models = GeometryReflectionModelCapture.snapshot();
        boolean modelPrepared = modelSnapshotPrepared(models);
        boolean modelValid = valid && modelPrepared && dynamicModels.ready();
        long submit = commands.currentSubmitIndex();
        bindModels(encoder, material, modelValid, modelValid && dynamicModels.layerMask() != 0, submit);
        pagedTerrain.bind(encoder, submit, valid, disabled);

        var frame = device.frameStateTracker().previous();
        String reason = valid ? "paged-current" : "no-current-packet";
        recordReflectionBinding(frame == null ? submit : frame.frameId(), frame != null, submit, valid,
                valid ? 0 : 1 << INVALID_NO_PACKET_OR_DEVICE);
        if (imageLedger != null) {
            imageLedger.bind(encoder, commands, valid, currentGeneration, pagedTerrain.sourceRevision(),
                    currentOriginX, currentOriginY, currentOriginZ, currentOriginX, currentOriginY, currentOriginZ,
                    pagedTerrain.unknownLeaves(), reason);
        }
        if (BIND_RECEIPT_ENABLED) recordDynamicModelBinding(models, submit, valid, modelPrepared, modelValid);
    }

    private void bindModels(MTLRenderCommandEncoder encoder, BoundMaterial material, boolean modelValid,
            boolean modelArrayBound, long submit) {
        int fragment = MetalCompiledRenderPipeline.STAGE_FRAGMENT;
        if (GeometryReflectionModelCapture.entityTextureArrayEnabled()) {
            MetalGpuTexture array = modelArrayBound ? dynamicModels.texture() : entityTextureArray;
            MetalGpuSampler selectedSampler = modelArrayBound ? dynamicModels.sampler() : entityTextureArraySampler;
            MetalGpuSampler sampler = selectedSampler != null && !selectedSampler.isClosed()
                    ? selectedSampler
                    : transparentArraySampler != null && !transparentArraySampler.isClosed()
                            ? transparentArraySampler : material.sampler();
            encoder.setTexture(array.nativeHandle(), GeometryReflectionEntityTextureArray.TEXTURE_SLOT, fragment);
            encoder.setSampler(sampler.nativeHandle(), GeometryReflectionEntityTextureArray.SAMPLER_SLOT, fragment);
        }
        if (GeometryReflectionDynamicModels.active()) {
            encoder.setBuffer(modelValid ? dynamicModels.pin(submit) : disabled, 0,
                    GeometryReflectionDynamicModels.BUFFER_SLOT, fragment);
        }
    }

    private record BoundMaterial(MetalGpuTextureView view, MetalGpuSampler sampler, boolean valid) { }

    private void recordDynamicModelBinding(GeometryReflectionModelCapture.Snapshot models, long submit,
            boolean terrainValid, boolean prepared, boolean bound) {
        if (lastModelBindingReceiptFrame == models.frame() && lastModelBindingReceiptSubmit == submit) return;
        lastModelBindingReceiptFrame = models.frame();
        lastModelBindingReceiptSubmit = submit;
        Metallum.LOGGER.info("GEOMETRY_REFLECTION_DYNAMIC_BIND frame={} submit={} revision={} prepared_revision={} "
                        + "sources={} triangles={} terrain_valid={} model_prepared={} model_bound={} bound_layers={}",
                models.frame(), submit, models.revision(), dynamicModels == null ? -1 : dynamicModels.revision(),
                models.sources().size(),
                models.triangles(), terrainValid, prepared, bound, bound ? dynamicModels.layerMask() : 0);
    }

    boolean modelsPending() {
        if (pagedTerrain != null && GeometryReflectionRuntime.active()
                && pagedTerrain.needsPublication(GeometryReflectionScene.global().terrainPageFrame())) return true;
        return terrainReady() && GeometryReflectionDynamicModels.active() && GeometryReflectionRuntime.active()
                && !modelSnapshotPrepared(GeometryReflectionModelCapture.snapshot());
    }

    private boolean terrainReady() {
        return pagedTerrain == null ? current >= 0 : pagedReady;
    }

    private boolean modelSnapshotPrepared(GeometryReflectionModelCapture.Snapshot source) {
        return dynamicModels != null && dynamicModels.matches(source, currentOriginX, currentOriginY, currentOriginZ);
    }

    private void prepareDynamicModels(MetalCommandEncoder commands) {
        ensureTransparentEntityArray(commands);
        var source = GeometryReflectionModelCapture.snapshot();
        if (terrainReady() && source.worldIdentity() != null
                && source.worldIdentity() == net.minecraft.client.Minecraft.getInstance().level
                && GeometryReflectionRuntime.active()
                && !Boolean.getBoolean("metallum.geometryReflection.diagnosticTransparentModelArray")) {
            dynamicModels.prepare(commands, source, currentOriginX, currentOriginY, currentOriginZ);
        } else {
            dynamicModels.disable(source, currentOriginX, currentOriginY, currentOriginZ);
        }
    }

    /** Publishes any pending geometry and copies selected vanilla-path textures before a render encoder opens. */
    void prepareEntityTextureArrayUploads(MetalCommandEncoder commands) {
        if (closed || !GeometryReflectionModelCapture.entityTextureArrayEnabled()) return;
        prepareForSubmit(commands);
        if (GeometryReflectionDynamicModels.active()) {
            prepareDynamicModels(commands);
            return;
        }
        if (Boolean.getBoolean("metallum.geometryReflection.diagnosticTransparentModelArray")) {
            ensureTransparentEntityArray(commands);
            return;
        }
        if (current < 0) {
            ensureTransparentEntityArray(commands);
            return;
        }
        List<GeometryReflectionEntityTextureArray.Material> wanted = modelArrayMaterials[current];
        if (wanted == null || wanted.isEmpty()) {
            rejectedArrayMaterials = List.of();
            if (entityTextureArray == null || entityTextureArray.isClosed() || !uploadedArrayMaterials.isEmpty()) {
                ensureTransparentEntityArray(commands, true);
            }
            return;
        }
        if (GeometryReflectionEntityTextureArray.sameMaterials(wanted, uploadedArrayMaterials)
                && entityTextureArray != null && !entityTextureArray.isClosed()
                && entityTextureArraySampler != null && !entityTextureArraySampler.isClosed()) return;
        List<ResolvedArraySource> sources = resolveArraySources(wanted);
        if (sources.size() != wanted.size()) {
            // Keep block/chest reflection valid. An unavailable/reloaded model texture samples a
            // transparent array until the next ordinary renderer capture supplies a fresh identity.
            if (!GeometryReflectionEntityTextureArray.sameMaterials(wanted, rejectedArrayMaterials)) {
                ensureTransparentEntityArray(commands, true);
                rejectedArrayMaterials = List.copyOf(wanted);
            }
            return;
        }
        rejectedArrayMaterials = List.of();
        ResolvedArraySource first = sources.get(0);
        boolean diagnosticUpload = UPLOAD_DIAGNOSTICS && uploadDiagnosticCount++ < 4;
        if (diagnosticUpload) {
            Metallum.LOGGER.info("METALLUM_BENCHMARK EVENT=ENTITY_ARRAY_UPLOAD phase=BEGIN pid={} submit={} generation={} "
                            + "sources={} extent={}x{} mips={} sampler={} source_sha256={}",
                    ProcessHandle.current().pid(), commands.currentSubmitIndex(), currentGeneration, sources.size(),
                    first.texture().getWidth(0), first.texture().getHeight(0), first.texture().getMipLevels(),
                    first.descriptor().samplerKey(), System.getenv("METALLUM_BENCHMARK_SOURCE_SHA256"));
            commands.noteGeometryArrayUploadDiagnostic();
        }
        try {
            ensureEntityArrayShape(first.texture());
            for (int mip = 0; mip < first.texture().getMipLevels(); mip++) {
                for (int layer = 0; layer < GeometryReflectionEntityTextureArray.LEGACY_MAX_LAYERS; layer++) {
                    ResolvedArraySource source = sources.get(Math.min(layer, sources.size() - 1));
                    commands.copyTextureToTextureSlice(source.texture(), entityTextureArray, mip, 0, layer);
                }
            }
            entityTextureArraySampler = first.sampler();
            uploadedArrayMaterials = List.copyOf(wanted);
            rejectedArrayMaterials = List.of();
            if (diagnosticUpload) Metallum.LOGGER.info("METALLUM_BENCHMARK EVENT=ENTITY_ARRAY_UPLOAD phase=END pid={} submit={} generation={} layers={} status=UPLOADED",
                    ProcessHandle.current().pid(), commands.currentSubmitIndex(), currentGeneration, sources.size());
        } catch (RuntimeException uploadFailure) {
            if (diagnosticUpload) Metallum.LOGGER.info("METALLUM_BENCHMARK EVENT=ENTITY_ARRAY_UPLOAD phase=FAILED exception={}", uploadFailure.getClass().getSimpleName());
            // A new experimental texture must not disable the existing block/chest path.
            ensureTransparentEntityArray(commands, true);
            rejectedArrayMaterials = List.copyOf(wanted);
        }
    }

    private List<ResolvedArraySource> resolveArraySources(
            List<GeometryReflectionEntityTextureArray.Material> materials) {
        java.util.ArrayList<ResolvedArraySource> resolved = new java.util.ArrayList<>(materials.size());
        for (GeometryReflectionEntityTextureArray.Material descriptor : materials) {
            ResolvedArraySource source = GeometryReflectionDynamicModelGpu.resolveArraySource(device, descriptor);
            if (source == null) return List.of();
            resolved.add(source);
        }
        if (resolved.isEmpty()) return List.of();
        ResolvedArraySource first = resolved.get(0);
        for (ResolvedArraySource source : resolved) {
            if (source.texture().getWidth(0) != first.texture().getWidth(0)
                    || source.texture().getHeight(0) != first.texture().getHeight(0)
                    || source.texture().getMipLevels() != first.texture().getMipLevels()
                    || !source.descriptor().samplerKey().equals(first.descriptor().samplerKey())) return List.of();
        }
        return List.copyOf(resolved);
    }

    private void ensureEntityArrayShape(MetalGpuTexture source) {
        if (entityTextureArray != null && !entityTextureArray.isClosed()
                && entityTextureArray.getWidth(0) == source.getWidth(0)
                && entityTextureArray.getHeight(0) == source.getHeight(0)
                && entityTextureArray.getMipLevels() == source.getMipLevels()) return;
        retireEntityArray();
        entityTextureArray = (MetalGpuTexture) device.createTexture("Metallum entity reflection texture array",
                GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM,
                source.getWidth(0), source.getHeight(0), GeometryReflectionEntityTextureArray.LEGACY_MAX_LAYERS,
                source.getMipLevels());
        uploadedArrayMaterials = List.of();
        rejectedArrayMaterials = List.of();
        entityTextureArraySampler = null;
    }

    private void ensureTransparentEntityArray(MetalCommandEncoder commands) {
        ensureTransparentEntityArray(commands, false);
    }

    private void ensureTransparentEntityArray(MetalCommandEncoder commands, boolean forceUpload) {
        boolean alreadyTransparent = entityTextureArray != null && !entityTextureArray.isClosed()
                && entityTextureArray.getWidth(0) == 1 && entityTextureArray.getHeight(0) == 1
                && entityTextureArray.getMipLevels() == 1 && uploadedArrayMaterials.isEmpty();
        if (alreadyTransparent && !forceUpload) return;
        if (entityTextureArray == null || entityTextureArray.isClosed()
                || entityTextureArray.getWidth(0) != 1 || entityTextureArray.getHeight(0) != 1
                || entityTextureArray.getMipLevels() != 1) {
            retireEntityArray();
            entityTextureArray = (MetalGpuTexture) device.createTexture("Metallum empty entity reflection texture array",
                    GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM,
                    1, 1, GeometryReflectionEntityTextureArray.LEGACY_MAX_LAYERS, 1);
        }
        ByteBuffer transparent = ByteBuffer.allocateDirect(4);
        transparent.putInt(0).flip();
        for (int layer = 0; layer < GeometryReflectionEntityTextureArray.LEGACY_MAX_LAYERS; layer++) {
            commands.writeToTexture(entityTextureArray, transparent.duplicate(), 0, layer, 0, 0, 1, 1);
        }
        uploadedArrayMaterials = List.of();
        entityTextureArraySampler = null;
        if (transparentArraySampler == null || transparentArraySampler.isClosed()) {
            transparentArraySampler = (MetalGpuSampler) device.createSampler(AddressMode.CLAMP_TO_EDGE,
                    AddressMode.CLAMP_TO_EDGE, FilterMode.NEAREST, FilterMode.NEAREST, 1,
                    OptionalDouble.of(0.0));
        }
    }

    private void retireEntityArray() {
        if (entityTextureArray != null && !entityTextureArray.isClosed()) entityTextureArray.close();
        entityTextureArray = null;
        uploadedArrayMaterials = List.of();
        entityTextureArraySampler = null;
    }

    private BoundMaterial resolveChestAtlasBinding() {
        var atlas = resolveBorrowedAtlas();
        return new BoundMaterial((MetalGpuTextureView) atlas.getTextureView(),
                (MetalGpuSampler) atlas.getSampler(), true);
    }

    private BoundMaterial resolveBoundMaterial() {
        // This borrows TextureManager-owned objects. Metal texture/view/sampler close paths
        // enqueue native releases until in-flight submits complete; if a reload has already
        // closed one, the packet binds fallback and is marked invalid below.
        if (current >= 0 && modelTextureIds[current] != null) {
            BoundMaterial cached = boundMaterials[current];
            if (cached != null && !cached.view().isClosed() && !cached.view().texture().isClosed()
                    && !cached.sampler().isClosed()) return cached;
            try {
                var identifier = net.minecraft.resources.Identifier.parse(modelTextureIds[current]);
                var texture = net.minecraft.client.Minecraft.getInstance().getTextureManager().getTexture(identifier);
                var gpuTexture = texture.getTexture();
                if (gpuTexture != null && !gpuTexture.isClosed()
                        && texture.getTextureView() instanceof MetalGpuTextureView view
                        && view.texture() == gpuTexture && !view.isClosed()
                        && texture.getSampler() instanceof MetalGpuSampler sampler && !sampler.isClosed()) {
                    return boundMaterials[current] = new BoundMaterial(view, sampler, true);
                }
            } catch (RuntimeException staleTexture) {
                // The placeholder binding below is safe, but the model packet must stay disabled.
            }
            var fallback = resolveBorrowedAtlas();
            return boundMaterials[current] = new BoundMaterial((MetalGpuTextureView) fallback.getTextureView(),
                    (MetalGpuSampler) fallback.getSampler(), false);
        }
        var atlas = resolveBorrowedAtlas();
        return new BoundMaterial((MetalGpuTextureView) atlas.getTextureView(),
                (MetalGpuSampler) atlas.getSampler(), true);
    }
    private boolean prepareRegionalProtection(MetalCommandEncoder commands,GeometryReflectionScene scene) {
        if(closed||current<0){regionalFailure=closed?"device-closed":"no-current-geometry-packet";return false;}
        if(GeometryReflectionRuntime.profileMode()!=GeometryReflectionRuntime.ProfileMode.FULL) {
            currentModelSuppressionMask = 0; return true;
        }
        int modelSuppressionMask = scene.presentedModelSuppressionMask(currentGeneration);
        guardSlots.advanceCompleted(commands.completedSubmitIndex());
        regionalFailure="NONE";
        // At most two nonblocking copy/ACK attempts if another source changes during the CPU copy.
        for(int attempt=0;attempt<2;attempt++) {
            var plan=scene.regionalProtection(currentGeneration);
            if(plan==null||!plan.supported()){regionalFailure="certificate-unsupported-or-unavailable";return false;}
            regionalGuardHighWater=Math.max(regionalGuardHighWater,plan.guardCount());
            if(plan==currentGuardPlan && modelSuppressionMask==currentModelSuppressionMask
                    && scene.regionalModelDecisionCurrent(plan,currentGeneration,modelSuppressionMask))return true;
            if(plan.guardCount()==0) {
                if(!scene.acknowledgeRegionalProtection(plan,currentGeneration,modelSuppressionMask)){regionalFailure="empty-guard-ACK-raced";continue;}
                int retired=currentGuard;currentGuard=-1;currentGuardPlan=plan;currentModelSuppressionMask=modelSuppressionMask;
                if(retired>=0)guardSlots.retire(retired);
                if(BIND_RECEIPT_ENABLED)Metallum.LOGGER.info("GEOMETRY_REFLECTION_REGIONAL_ACK guards=0 sections=[] bytes={} revision={} generation={} source_current={} display_only_stale={}",
                        plan.byteLength(),plan.revision(),currentGeneration,!plan.displayOnlyStale(),plan.displayOnlyStale());
                regionalAckCount++;
                return true;
            }
            long submit = commands.currentSubmitIndex();
            int free=guardSlots.findWritableSlot(currentGuard);
            if(free<0){regionalFailure="guard-slots-exhausted";
                if(lastExhaustionSubmit!=submit){
                    regionalSlotExhaustionCount++;lastExhaustionSubmit=submit;
                    if(BIND_RECEIPT_ENABLED)Metallum.LOGGER.warn(
                            "GEOMETRY_REFLECTION_GUARD_PRESSURE submit={} completed_submit={} current_slot={} slots={}",
                            submit,commands.completedSubmitIndex(),currentGuard,
                            guardSlots.diagnosticState(currentGuard,submit));
                }
                return false;} // Never rewrite an in-flight guard buffer or leak stale B hits.
            plan.copyTo(guardContents[free]);
            guardContents[free].set(java.lang.foreign.ValueLayout.JAVA_FLOAT, GeometryReflectionRegionalProtection.MODEL_MASK_BYTE_OFFSET, modelSuppressionMask);
            if(!scene.acknowledgeRegionalProtection(plan,currentGeneration,modelSuppressionMask)){regionalFailure="copied-guard-ACK-raced";continue;}
            guardSlots.publish(free);int retired=currentGuard;currentGuard=free;currentGuardPlan=plan;currentModelSuppressionMask=modelSuppressionMask;
            if(retired>=0)guardSlots.retire(retired);
            if(BIND_RECEIPT_ENABLED)Metallum.LOGGER.info("GEOMETRY_REFLECTION_REGIONAL_ACK guards={} sections={} bytes={} revision={} generation={} source_current={} display_only_stale={}",
                    plan.guardCount(),plan.guardSections(),plan.byteLength(),plan.revision(),currentGeneration,
                    !plan.displayOnlyStale(),plan.displayOnlyStale());
            regionalAckCount++;regionalGuardBytesCopied+=plan.byteLength();
            return true;
        }
        regionalFailure="post-copy-regional-ACK-rejected";
        return false;
    }
    private void recordRegionalState(GeometryReflectionScene scene,boolean bindingValid) {
        if(!BIND_RECEIPT_ENABLED||GeometryReflectionRuntime.profileMode()!=GeometryReflectionRuntime.ProfileMode.FULL)return;
        int preservedKnown=scene.regionalPresentedKnownCount();regionalKnownHighWater=Math.max(regionalKnownHighWater,preservedKnown);
        if(regionalBindingObserved&&previousRegionalBinding&&!bindingValid)regionalDisableCount++;
        previousRegionalBinding=bindingValid;regionalBindingObserved=true;
        long now=System.nanoTime();if(lastRegionalStateReceipt!=Long.MIN_VALUE&&now-lastRegionalStateReceipt<1_000_000_000L)return;
        lastRegionalStateReceipt=now;
        Metallum.LOGGER.info("GEOMETRY_REFLECTION_REGIONAL_STATE enabled=true binding_valid={} cause={} current_guards={} guards_high_water={} preserved_known={} known_high_water={} coverage_cells={} ring_slots={} ring_bytes={} ack_count={} guard_bytes_copied={} global_disable_transitions={} slot_pressure_submits={} frame_id={} frame_id_source={} frame_submit={} frame_bind_attempts={} frame_valid_binds={} frame_disabled_binds={} bind_attempts_total={} valid_binds_total={} disabled_binds_total={} frames_any_disabled={} frames_all_disabled={} frames_no_covering_draw={} invalid_frame_run={} invalid_frame_run_max={} all_disabled_run={} all_disabled_run_max={} disabled_source_authority_binds={} disabled_source_authority_frames={} disabled_slot_pressure_binds={} disabled_slot_pressure_frames={} disabled_unsupported_binds={} disabled_unsupported_frames={} disabled_ack_race_binds={} disabled_ack_race_frames={} disabled_hard_fence_binds={} disabled_hard_fence_frames={} disabled_no_packet_binds={} disabled_no_packet_frames={} disabled_other_binds={} disabled_other_frames={}",
                bindingValid, bindingValid?"none":!"NONE".equals(regionalFailure)?regionalFailure:bindValidity.reason(),currentGuardPlan==null?0:currentGuardPlan.guardCount(),
                regionalGuardHighWater,preservedKnown,regionalKnownHighWater,GeometryReflectionRangeConfig.COVERAGE_CELLS,
                guardBuffers.length, (long)guardBuffers.length*GeometryReflectionRegionalProtection.MAX_FLOATS*4L,regionalAckCount,
                regionalGuardBytesCopied,regionalDisableCount,regionalSlotExhaustionCount,
                currentReflectionFrameId,currentReflectionFrameIdFromRenderer?"renderer":"submit-fallback",
                currentReflectionFrameLastSubmit,currentReflectionFrameAttempts,currentReflectionFrameValid,
                currentReflectionFrameDisabled,reflectionBindAttempts,reflectionValidBindAttempts,
                reflectionDisabledBindAttempts,reflectionFramesWithAnyDisabled,
                reflectionFramesAllAttemptedDisabled,reflectionFramesWithoutCoveringDraw,
                reflectionConsecutiveDisabledFrames,reflectionLongestDisabledFrames,
                reflectionConsecutiveAllDisabledFrames,reflectionLongestAllDisabledFrames,
                reflectionInvalidByReason[INVALID_SOURCE_AUTHORITY],reflectionInvalidFramesByReason[INVALID_SOURCE_AUTHORITY],
                reflectionInvalidByReason[INVALID_GUARD_SLOTS],reflectionInvalidFramesByReason[INVALID_GUARD_SLOTS],
                reflectionInvalidByReason[INVALID_GUARD_UNSUPPORTED],reflectionInvalidFramesByReason[INVALID_GUARD_UNSUPPORTED],
                reflectionInvalidByReason[INVALID_GUARD_ACK_RACE],reflectionInvalidFramesByReason[INVALID_GUARD_ACK_RACE],
                reflectionInvalidByReason[INVALID_HARD_FENCE],reflectionInvalidFramesByReason[INVALID_HARD_FENCE],
                reflectionInvalidByReason[INVALID_NO_PACKET_OR_DEVICE],reflectionInvalidFramesByReason[INVALID_NO_PACKET_OR_DEVICE],
                reflectionInvalidByReason[INVALID_OTHER],reflectionInvalidFramesByReason[INVALID_OTHER]);
    }
    private void recordReflectionBinding(long frameId, boolean rendererFrameId, long submit,
            boolean valid, int invalidReasonMask) {
        if (currentReflectionFrameId != frameId || currentReflectionFrameIdFromRenderer != rendererFrameId) {
            finishReflectionFrame();
            if (currentReflectionFrameId != Long.MIN_VALUE && currentReflectionFrameIdFromRenderer
                    && rendererFrameId && frameId > currentReflectionFrameId + 1L) {
                reflectionFramesWithoutCoveringDraw += frameId - currentReflectionFrameId - 1L;
                reflectionConsecutiveDisabledFrames = 0L;
                reflectionConsecutiveAllDisabledFrames = 0L;
            } else if (currentReflectionFrameIdFromRenderer != rendererFrameId) {
                reflectionConsecutiveDisabledFrames = 0L;
                reflectionConsecutiveAllDisabledFrames = 0L;
            }
            currentReflectionFrameId = frameId;
            currentReflectionFrameIdFromRenderer = rendererFrameId;
            currentReflectionFrameAttempts = 0;
            currentReflectionFrameValid = 0;
            currentReflectionFrameDisabled = 0;
            currentReflectionFrameInvalidReasonMask = 0;
        }
        currentReflectionFrameLastSubmit = submit;
        currentReflectionFrameAttempts++;
        reflectionBindAttempts++;
        if (valid) {
            currentReflectionFrameValid++;
            reflectionValidBindAttempts++;
        } else {
            currentReflectionFrameDisabled++;
            reflectionDisabledBindAttempts++;
            currentReflectionFrameInvalidReasonMask |= invalidReasonMask;
            for (int reason = 0; reason < INVALID_REASON_COUNT; reason++) {
                if ((invalidReasonMask & (1 << reason)) != 0) reflectionInvalidByReason[reason]++;
            }
        }
    }
    private void finishReflectionFrame() {
        if (currentReflectionFrameId == Long.MIN_VALUE) return;
        if (currentReflectionFrameAttempts == 0) {
            reflectionFramesWithoutCoveringDraw++;
            reflectionConsecutiveDisabledFrames = 0L;
            reflectionConsecutiveAllDisabledFrames = 0L;
            return;
        }
        if (currentReflectionFrameDisabled > 0) {
            reflectionFramesWithAnyDisabled++;
            reflectionConsecutiveDisabledFrames++;
            reflectionLongestDisabledFrames = Math.max(reflectionLongestDisabledFrames,
                    reflectionConsecutiveDisabledFrames);
            if (currentReflectionFrameValid == 0) {
                reflectionFramesAllAttemptedDisabled++;
                reflectionConsecutiveAllDisabledFrames++;
                reflectionLongestAllDisabledFrames = Math.max(reflectionLongestAllDisabledFrames,
                        reflectionConsecutiveAllDisabledFrames);
            } else {
                reflectionConsecutiveAllDisabledFrames = 0L;
            }
            for (int reason = 0; reason < INVALID_REASON_COUNT; reason++) {
                if ((currentReflectionFrameInvalidReasonMask & (1 << reason)) != 0) {
                    reflectionInvalidFramesByReason[reason]++;
                }
            }
        } else {
            reflectionConsecutiveDisabledFrames = 0L;
            reflectionConsecutiveAllDisabledFrames = 0L;
        }
    }
    private static int invalidReasonMask(String regionalFailure, String predicateReason) {
        int mask = 0;
        int regionalReason = regionalFailureReasonIndex(regionalFailure);
        int predicate = predicateReasonIndex(predicateReason);
        if (regionalReason >= 0) mask |= 1 << regionalReason;
        if (predicate >= 0) mask |= 1 << predicate;
        return mask != 0 ? mask : 1 << INVALID_OTHER;
    }
    private static int regionalFailureReasonIndex(String regionalFailure) {
        if ("guard-slots-exhausted".equals(regionalFailure)) return INVALID_GUARD_SLOTS;
        if ("certificate-unsupported-or-unavailable".equals(regionalFailure)) return INVALID_GUARD_UNSUPPORTED;
        if (regionalFailure.contains("ACK")) return INVALID_GUARD_ACK_RACE;
        if ("device-closed".equals(regionalFailure) || "no-current-geometry-packet".equals(regionalFailure))
            return INVALID_NO_PACKET_OR_DEVICE;
        return -1;
    }
    private static int predicateReasonIndex(String predicateReason) {
        if ("source-authority-stale".equals(predicateReason)) return INVALID_SOURCE_AUTHORITY;
        if ("runtime-inactive".equals(predicateReason) || "stale-source-expired".equals(predicateReason)
                || "world-identity-mismatch".equals(predicateReason) || "atlas-epoch-mismatch".equals(predicateReason)
                || "below-hard-floor".equals(predicateReason) || "packet-generation-mismatch".equals(predicateReason)
                || "uncertified-packet".equals(predicateReason)) return INVALID_HARD_FENCE;
        if ("no-current-packet".equals(predicateReason) || "device-closed".equals(predicateReason))
            return INVALID_NO_PACKET_OR_DEVICE;
        return -1;
    }
    /** Transition-only receipt for explicit diagnostics; coalesces and emits at most 4/s. */
    private void recordBindReceipt(boolean valid) {
        int selectedSlot = valid ? current : -1;
        int packetOriginX = current < 0 ? -1 : currentOriginX;
        int packetOriginY = current < 0 ? -1 : currentOriginY;
        int packetOriginZ = current < 0 ? -1 : currentOriginZ;
        if (!observedBindReceipt.sameTransition(valid, selectedSlot, bindValidity.reason(),
                bindValidity.requestedGeneration(), bindValidity.packetGeneration(),
                bindValidity.presentedGeneration(), bindValidity.hardFloor(),
                packetOriginX, packetOriginY, packetOriginZ,
                bindValidity.targetOriginX(), bindValidity.targetOriginY(), bindValidity.targetOriginZ(),
                bindValidity.presentedOriginX(), bindValidity.presentedOriginY(), bindValidity.presentedOriginZ(),
                bindValidity.certified(), bindValidity.transitionRevision(), bindValidity.transitionReason(),
                bindValidity.hardInvalidationReason().diagnosticName(), bindValidity.hardInvalidationRevision())) {
            observedBindReceipt.set(valid, selectedSlot, bindValidity.reason(), bindValidity.requestedGeneration(),
                    bindValidity.packetGeneration(), bindValidity.presentedGeneration(), bindValidity.hardFloor(),
                    packetOriginX, packetOriginY, packetOriginZ,
                    bindValidity.targetOriginX(), bindValidity.targetOriginY(), bindValidity.targetOriginZ(),
                    bindValidity.presentedOriginX(), bindValidity.presentedOriginY(), bindValidity.presentedOriginZ(),
                    bindValidity.acknowledgedAgeNanos(), bindValidity.staleAgeNanos(), bindValidity.certified(),
                    bindValidity.transitionRevision(), bindValidity.transitionReason(),
                    bindValidity.hardInvalidationReason().diagnosticName(), bindValidity.hardInvalidationRevision());
            pendingBindReceipt.copyFrom(observedBindReceipt);
            hasPendingBindReceipt = true;
        } else {
            observedBindReceipt.updateAges(bindValidity.acknowledgedAgeNanos(), bindValidity.staleAgeNanos());
            if (hasPendingBindReceipt) {
                pendingBindReceipt.updateAges(bindValidity.acknowledgedAgeNanos(), bindValidity.staleAgeNanos());
            }
        }
        if (!hasPendingBindReceipt) return;
        long now = System.nanoTime();
        if (lastBindReceiptNanos == Long.MIN_VALUE || now - lastBindReceiptNanos >= BIND_RECEIPT_INTERVAL_NANOS) {
            Metallum.LOGGER.info("GEOMETRY_REFLECTION_BIND_RECEIPT {}", pendingBindReceipt.format());
            hasPendingBindReceipt = false;
            lastBindReceiptNanos = now;
        }
    }
    @Override public void close() {
        if (closed) return; closed = true;
        if (imageLedger != null) { imageLedger.close(); imageLedger = null; }
        if (pagedTerrain != null) { pagedTerrain.close(); pagedTerrain = null; }
        retireEntityArray();
        if (dynamicModels != null) dynamicModels.close();
        if (transparentArraySampler != null && !transparentArraySampler.isClosed()) transparentArraySampler.close();
        currentPacketView = null;
        java.util.Arrays.fill(backingIdentities, null);
        ChestReflectionSources.clearIfInitialized();
        GeometryReflectionScene.global().deviceClosed();
        if (!MetalNativeBridge.isNullHandle(disabled)) device.queueResourceRelease(disabled);
        for (int mask = 1; mask < modelGuardHeaders.length; mask++) {
            MemorySegment header = modelGuardHeaders[mask];
            if (header != null && !MetalNativeBridge.isNullHandle(header)) device.queueResourceRelease(header);
        }
        for (MemorySegment buffer : buffers) if (!MetalNativeBridge.isNullHandle(buffer)) device.queueResourceRelease(buffer);
        currentGuardPlan=null;
        for(MemorySegment buffer:guardBuffers)if(buffer!=null&&!MetalNativeBridge.isNullHandle(buffer))device.queueResourceRelease(buffer);
    }
}
