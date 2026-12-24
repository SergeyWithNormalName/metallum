package com.metallum.client.lighting.reflection.geometry;

import com.metallum.Metallum;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import net.fabricmc.loader.api.FabricLoader;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import org.lwjgl.system.MemoryUtil;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.core.SectionPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import com.metallum.client.renderer.temporal.EntityRenderStateAccessor;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.mixin.render.RenderSetupTextureBindingAccessor;
import com.metallum.mixin.render.RenderSetupTexturesAccessor;
import com.metallum.mixin.render.RenderTypeStateAccessor;

/**
 * Captures current posed vertices from ordinary world submissions. Selected living owners
 * omitted by the camera can submit their current model to an isolated CPU-only collector.
 *
 * The seam admits the block atlas and bounded direct cutout textures. The legacy material
 * route accepts one direct texture; the dynamic texture-array route can hold sixteen compatible
 * one-mip nearest textures. Avatar skin alpha is tested as a cutout. Other translucent, emissive,
 * decal, oversized and custom GPU submissions fail closed.
 */
public final class GeometryReflectionModelCapture {
    public static final int MAX_RETAINED_OWNERS = 32;
    public static final int MAX_TRIANGLES_PER_OWNER = 512;
    public static final int MAX_TRIANGLES_PER_MODEL = 256;
    public static final int MAX_TRIANGLES_PER_FRAME = 2048;
    public static final int MAX_CAPTURED_OWNERS_PER_FRAME = GeometryReflectionOwnerAdmission.MAX_OWNERS;
    public static final int MAX_MODELS_PER_OWNER = 12;
    public static final int MAX_OFFSCREEN_RETENTION_FRAMES = 30;
    private static final boolean REQUESTED = Boolean.parseBoolean(
            System.getProperty("metallum.geometryReflection.models", "true"));
    private static final boolean ENTITY_ARRAY_REQUESTED = REQUESTED
            && Boolean.parseBoolean(System.getProperty("metallum.geometryReflection.entityTextureArray", "true"));
    /** Bounded diagnostic isolation: keep the shader/transparent array binding, publish no models. */
    private static final boolean DIAGNOSTIC_ARRAY_WITHOUT_MODELS = ENTITY_ARRAY_REQUESTED
            && Boolean.getBoolean("metallum.geometryReflection.diagnosticArrayWithoutModels");
    private static final boolean OWNER_ADMISSION_DIAGNOSTICS = Boolean.getBoolean(
            "metallum.geometryReflection.ownerAdmissionDiagnostics");
    private static final UUID DIAGNOSTIC_COW = UUID.fromString("58f302e8-eb07-49ee-b754-eb923bd1d01e");
    private static final UUID DIAGNOSTIC_PIG = UUID.fromString("e3a9f91e-7c76-4e01-a008-66eeecc43915");
    private static final Set<String> DIAGNOSTIC_ONCE = new HashSet<>();
    private static final int MAX_DIAGNOSTIC_EVENTS = 48;
    private static int diagnosticEvents;
    private static boolean diagnosticFixtureCheckpointLogged;
    private static boolean lastAdmissionPending;
    private static int lastAdmissionCount;
    private static int lastFixtureAdmissionCount;
    private static String lastAdmissionOwners = "none";
    private static long lastAdmissionFrame = -1L;
    private static long textureResourceGeneration;
    private static final ThreadLocal<NodeCapture> CURRENT = new ThreadLocal<>();
    private static long nextFrame;
    private static FrameCapture frame;
    private static Object sourceWorld;
    private static final LinkedHashMap<OwnerKey, RetainedOwner> RETAINED = new LinkedHashMap<>();
    private static final Map<SubmitNodeStorage, GeometryReflectionOwnerAdmission.Frame> PENDING_ADMISSION =
            new WeakHashMap<>();
    private static final GeometryReflectionModelSourceCache SOURCE_CACHE = new GeometryReflectionModelSourceCache();
    private static volatile Snapshot latest = new Snapshot(0, null, List.of(), 0, 0, 0, 0);

    private GeometryReflectionModelCapture() { }

    /** Legacy Geometry or the shared dynamic model path used by Hybrid. */
    public static boolean enabled() {
        return REQUESTED && !DIAGNOSTIC_ARRAY_WITHOUT_MODELS
                && (GeometryReflectionRuntime.active()
                    || GeometryReflectionDynamicModels.active() && GeometryReflectionRuntime.computeSourcesActive());
    }

    /** Entity texture arrays have a separate startup override for the legacy material path. */
    public static boolean entityTextureArrayEnabled() { return ENTITY_ARRAY_REQUESTED; }

    public static long resourceGeneration() { return textureResourceGeneration; }

    /** One bounded checkpoint for the opt-in receiver diagnostic after fixture bootstrap. */
    public static void diagnosticBenchmarkFixtureReady() {
        if (!OWNER_ADMISSION_DIAGNOSTICS || diagnosticFixtureCheckpointLogged) return;
        diagnosticFixtureCheckpointLogged = true;
        diagnosticOnce("fixture-checkpoint", "fixture-checkpoint",
                "event=fixture_ready_prepass frame=" + lastAdmissionFrame
                        + " pending=" + lastAdmissionPending + " selected_count=" + lastAdmissionCount
                        + " fixture_selected_count=" + lastFixtureAdmissionCount
                        + " fixture_selected_owners=" + lastAdmissionOwners
                        + " source_count=" + latest.sources().size());
    }

    /** Bounded identity proof for the fixed Cow/Pig diagnostic fixture only. */
    public static void diagnosticEntityIdentity(Entity entity, UUID previous, UUID assigned) {
        if (!OWNER_ADMISSION_DIAGNOSTICS || entity == null) return;
        String kind = entity.getType().toShortString();
        if (!isDiagnosticKind(kind)) return;
        if (!(DIAGNOSTIC_COW.equals(assigned) || DIAGNOSTIC_PIG.equals(assigned))) return;
        diagnosticOnce(kind, "identity-source",
                "event=identity_source kind=" + kind + " owner=" + assigned
                        + " state_uuid_before=" + previous + " state_uuid_after=" + assigned
                        + " path=EntityRenderDispatcher.extractEntity");
    }

    private static boolean isDiagnosticKind(String kind) {
        return "cow".equals(kind) || "pig".equals(kind);
    }

    private static String diagnosticKind(Object state) {
        if (!(state instanceof EntityRenderState entity)) return null;
        UUID uuid = ((EntityRenderStateAccessor) (Object) entity).metallum$getUuid();
        if (uuid != null && uuid.equals(localPlayerId())) return "local_player";
        if (DIAGNOSTIC_COW.equals(uuid)) return "cow";
        if (DIAGNOSTIC_PIG.equals(uuid)) return "pig";
        if (uuid == null && entity.entityType != null) {
            String kind = entity.entityType.toShortString();
            if (isDiagnosticKind(kind)) return kind;
        }
        return null;
    }

    private static boolean diagnosticOwner(OwnerDescription owner) {
        return owner != null && (DIAGNOSTIC_COW.equals(owner.token) || DIAGNOSTIC_PIG.equals(owner.token)
                || isLocalPlayer(owner));
    }

    private static void diagnosticOnce(String kind, String event, String payload) {
        if (!OWNER_ADMISSION_DIAGNOSTICS || diagnosticEvents >= MAX_DIAGNOSTIC_EVENTS) return;
        String key = kind + ":" + event;
        if (!DIAGNOSTIC_ONCE.add(key)) return;
        diagnosticEvents++;
        Metallum.LOGGER.info("REFLECTION_ENTITY_ADMISSION_DIAGNOSTIC {}", payload);
    }

    private static String pipelineName(RenderType type) {
        return type == null ? "null" : String.valueOf(type.pipeline());
    }

    /** Records ordinary world submissions before vanilla emits posed model vertices. */
    public static void collectAdmissionCandidate(SubmitNodeStorage storage, Object state, RenderType renderType) {
        if (isolatedPoseCapture()) return;
        EntityRenderState entity = state instanceof EntityRenderState value ? value : null;
        String kind = OWNER_ADMISSION_DIAGNOSTICS ? diagnosticKind(state) : null;
        UUID uuid = entity == null ? null : ((EntityRenderStateAccessor) (Object) entity).metallum$getUuid();
        if (OWNER_ADMISSION_DIAGNOSTICS && kind != null) {
            diagnosticOnce(kind, "hook-entered", "event=owner_admission_hook kind=" + kind
                    + " owner=" + uuid + " pipeline=" + pipelineName(renderType)
                    + " enabled=" + enabled() + " storage_present=" + (storage != null));
        }
        if (!enabled()) {
            if (kind != null) diagnosticOnce(kind, "candidate-disabled", "event=candidate_rejected kind=" + kind + " reason=feature_disabled");
            return;
        }
        if (storage == null) {
            if (kind != null) diagnosticOnce(kind, "candidate-storage", "event=candidate_rejected kind=" + kind + " reason=missing_submit_storage");
            return;
        }
        if (entity == null) return;
        if (entity.entityType == null) {
            if (kind != null) diagnosticOnce(kind, "candidate-type", "event=candidate_rejected kind=" + kind + " reason=missing_entity_type owner=" + uuid);
            return;
        }
        if (hidden(entity) || !supportedEntityPipeline(renderType, entity instanceof AvatarRenderState)) {
            if (kind != null) diagnosticOnce(kind, "candidate-pipeline", "event=candidate_rejected kind=" + kind
                    + " reason=unsupported_pipeline pipeline=" + pipelineName(renderType) + " owner=" + uuid);
            return;
        }
        if (!finite3(entity.x, entity.y, entity.z)) {
            if (kind != null) diagnosticOnce(kind, "candidate-position", "event=candidate_rejected kind=" + kind + " reason=nonfinite_position owner=" + uuid);
            return;
        }
        Object world = Minecraft.getInstance().level;
        if (uuid == null) {
            if (kind != null) diagnosticOnce(kind, "candidate-uuid", "event=candidate_rejected kind=" + kind + " reason=missing_uuid");
            return;
        }
        if (world == null) {
            if (kind != null) diagnosticOnce(kind, "candidate-world", "event=candidate_rejected kind=" + kind + " reason=missing_world owner=" + uuid);
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.gameRenderer == null) {
            if (kind != null) diagnosticOnce(kind, "candidate-renderer", "event=candidate_rejected kind=" + kind + " reason=missing_game_renderer owner=" + uuid);
            return;
        }
        Vec3 camera = minecraft.gameRenderer.mainCamera().position();
        if (!finite3(camera.x, camera.y, camera.z)) {
            if (kind != null) diagnosticOnce(kind, "candidate-camera", "event=candidate_rejected kind=" + kind + " reason=nonfinite_camera owner=" + uuid);
            return;
        }
        double dx = entity.x - camera.x, dy = entity.y - camera.y, dz = entity.z - camera.z;
        double distanceSquared = dx * dx + dy * dy + dz * dz;
        if (!Double.isFinite(distanceSquared)) {
            if (kind != null) diagnosticOnce(kind, "candidate-distance", "event=candidate_rejected kind=" + kind + " reason=nonfinite_distance owner=" + uuid);
            return;
        }
        offerWorldCandidate(storage, uuid, distanceSquared);
        if (kind != null) diagnosticOnce(kind, "candidate-offered", "event=candidate_offered kind=" + kind
                + " owner=" + uuid + " distance_squared=" + distanceSquared);
    }

    /** The live-world candidate list supplies current poses even when ordinary visibility culls an owner. */
    public static void offerWorldCandidate(SubmitNodeStorage storage, UUID owner, double distanceSquared) {
        PENDING_ADMISSION.computeIfAbsent(storage, ignored -> new GeometryReflectionOwnerAdmission.Frame(
                retainedOwnerIds(Minecraft.getInstance().level), localPlayerId(), capturedOwnerLimit())).offer(owner, distanceSquared);
    }

    private static int capturedOwnerLimit() {
        return GeometryReflectionDynamicModels.active() ? GeometryReflectionOwnerAdmission.MAX_DYNAMIC_OWNERS
                : MAX_CAPTURED_OWNERS_PER_FRAME;
    }

    private static List<UUID> retainedOwnerIds(Object world) {
        if (sourceWorld != world || RETAINED.isEmpty()) return List.of();
        List<UUID> owners = new ArrayList<>(Math.min(RETAINED.size(), MAX_RETAINED_OWNERS));
        for (OwnerKey key : RETAINED.keySet()) {
            if (key.world == world && key.token instanceof UUID uuid && owners.size() < MAX_RETAINED_OWNERS) {
                owners.add(uuid);
            }
        }
        return owners;
    }

    /** Read only model submits; no feature dispatcher, GPU upload or render execution. */
    public static void captureIsolatedModels(SubmitNodeStorage isolated) {
        if (!isolatedPoseCapture() || isolated == null) return;
        isolated.drainPhases(phase -> phase.sortInto((submit, ordered) -> {
            if (submit instanceof ModelFeatureRenderer.Submit<?> model) captureIsolatedModel(model);
        }));
    }

    /** Reflection-only entity work has no corresponding entity draw in the temporal pass. */
    public static boolean isolatedPoseCapture() {
        return frame != null && frame.isolatedPose;
    }

    public static void captureIsolatedPoses(Runnable capture) {
        FrameCapture current = frame;
        if (current == null || current.isolatedPose) return;
        current.isolatedPose = true;
        try {
            capture.run();
        } finally {
            current.isolatedPose = false;
        }
    }

    /** An admitted owner without usable vertices needs a current isolated submission. */
    public static List<GeometryReflectionOwnerAdmission.Candidate> missingCurrentPoses() {
        FrameCapture current = frame;
        if (current == null) return List.of();
        current.owners.values().removeIf(owner -> owner.triangleCount == 0 && !owner.exceededBudget);
        return current.admission.selected().stream()
                .filter(candidate -> current.owners.keySet().stream()
                        .noneMatch(owner -> owner.token.equals(candidate.owner())))
                .toList();
    }

    private static <S> void captureIsolatedModel(ModelFeatureRenderer.Submit<S> submit) {
        beginModel(submit);
        try {
            if (CURRENT.get() == null) return;
            PoseStack pose = new PoseStack();
            pose.last().set(submit.pose());
            VertexConsumer consumer = wrap(DISCARD_VERTICES);
            if (submit.sprite() != null) consumer = submit.sprite().wrap(consumer);
            submit.model().setupAnim(submit.state());
            submit.model().renderToBuffer(pose, consumer, submit.lightCoords(), submit.overlayCoords(), submit.tintedColor());
        } finally {
            endModel();
        }
    }

    private static final VertexConsumer DISCARD_VERTICES = new VertexConsumer() {
        @Override public VertexConsumer addVertex(float x, float y, float z) { return this; }
        @Override public VertexConsumer setColor(int red, int green, int blue, int alpha) { return this; }
        @Override public VertexConsumer setColor(int argb) { return this; }
        @Override public VertexConsumer setUv(float u, float v) { return this; }
        @Override public VertexConsumer setUv1(int u, int v) { return this; }
        @Override public VertexConsumer setUv2(int u, int v) { return this; }
        @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
        @Override public VertexConsumer setLineWidth(float width) { return this; }
    };

    /** Called around FeatureRenderDispatcher.prepareFrame after all ordinary submits are known. */
    public static void beginFrame(SubmitNodeStorage submits, Vec3 camera) {
        CURRENT.remove();
        GeometryReflectionOwnerAdmission.Frame admission = PENDING_ADMISSION.remove(submits);
        if (OWNER_ADMISSION_DIAGNOSTICS) {
            List<GeometryReflectionOwnerAdmission.Candidate> selected = admission == null
                    ? List.of() : admission.selected();
            lastAdmissionPending = admission != null;
            lastAdmissionCount = selected.size();
            List<UUID> fixtureSelected = selected.stream().map(GeometryReflectionOwnerAdmission.Candidate::owner)
                    .filter(owner -> DIAGNOSTIC_COW.equals(owner) || DIAGNOSTIC_PIG.equals(owner)).toList();
            lastFixtureAdmissionCount = fixtureSelected.size();
            lastAdmissionOwners = fixtureSelected.stream().map(UUID::toString)
                    .reduce((left, right) -> left + "," + right).orElse("none");
            lastAdmissionFrame = nextFrame;
        }
        if (!enabled()) {
            frame = null;
            if (sourceWorld != null || !RETAINED.isEmpty()) {
                RETAINED.clear();
                sourceWorld = null;
                latest = SOURCE_CACHE.update(null, ++nextFrame, List.of(), 0, 0);
                GeometryReflectionScene.global().modelSources(latest);
            }
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        Object world = minecraft.level;
        if (world == null) {
            frame = null;
            RETAINED.clear();
            sourceWorld = null;
            latest = SOURCE_CACHE.update(null, ++nextFrame, List.of(), 0, 0);
            GeometryReflectionScene.global().modelSources(latest);
            return;
        }
        if (sourceWorld != world) {
            RETAINED.clear();
            sourceWorld = world;
            latest = SOURCE_CACHE.update(world, ++nextFrame, List.of(), 0, 0);
            GeometryReflectionScene.global().modelSources(latest);
        } else {
            nextFrame++;
        }
        pruneExpiredOwners(world, nextFrame);
        frame = camera == null || !finite3(camera.x, camera.y, camera.z) ? null
                : new FrameCapture(nextFrame, world, camera, admission == null
                ? new GeometryReflectionOwnerAdmission.Frame() : admission);
    }

    /** Called after all ordinary entity and block-entity feature phases have executed. */
    public static void endFrame() {
        FrameCapture current = frame;
        frame = null;
        CURRENT.remove();
        if (current == null) return;

        // Retain live offscreen CPU meshes briefly for cheap recapture, but never publish their
        // old world-space poses. Expired and removed owners are pruned before packet assembly.
        for (var iterator = RETAINED.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            if (!ownerExists(current.world, entry.getKey())
                    || GeometryReflectionModelSourceCache.offscreenRetentionExpired(
                            current.frame, entry.getValue().lastSeenFrame)
                    || (entry.getKey().token instanceof UUID uuid
                            && current.admission.shouldRevokeRetained(uuid))) {
                iterator.remove();
            }
        }
        for (FrameOwner captured : current.owners.values()) {
            RetainedOwner previous = RETAINED.get(captured.key);
            if (captured.exceededBudget || captured.triangleCount == 0) {
                RETAINED.remove(captured.key);
                if (captured.exceededBudget) current.budgetDrops++;
                else current.unsupportedOwners++;
                continue;
            }
            if (previous == null && RETAINED.size() >= MAX_RETAINED_OWNERS) {
                // Admitted owners always fit. Retire an unseen retained mesh first.
                RETAINED.keySet().stream().filter(key -> !current.admission.admits((UUID) key.token))
                        .findFirst().ifPresent(RETAINED::remove);
            }
            RETAINED.put(captured.key, new RetainedOwner(captured, previous, current.frame));
        }

        List<RetainedOwner> visibleOwners = RETAINED.values().stream()
                .filter(owner -> owner.lastSeenFrame == current.frame)
                .sorted(java.util.Comparator.comparing(owner -> owner.sourceId))
                .toList();
        assignMaterialSlots(visibleOwners, current);
        List<Source> sources = new ArrayList<>(visibleOwners.size());
        RetainedOwner local = null;
        for (RetainedOwner owner : visibleOwners) {
            if (OWNER_ADMISSION_DIAGNOSTICS && owner.key.token.equals(current.localPlayerId)) local = owner;
            // A supported multipart pose must have all its materials before any part is visible to the BVH.
            if (owner.materialsReady) sources.addAll(owner.parts.values());
        }
        Snapshot cached = SOURCE_CACHE.update(current.world, current.frame, sources,
                current.unsupportedOwners, current.budgetDrops);
        if (OWNER_ADMISSION_DIAGNOSTICS && current.localPlayerId != null) {
            String outcome;
            if (!current.admission.admits(current.localPlayerId)) outcome = "no_eligible_submit";
            else if (local == null) outcome = "no_current_mesh";
            else if (!local.materialsReady) outcome = "no_texture_slot";
            else outcome = "published";
            diagnosticOnce("local_player", outcome, "event=local_reflection_source result=" + outcome
                    + " frame=" + current.frame + " revision=" + cached.revision());
        }
        latest = cached;
        GeometryReflectionScene.global().modelSources(cached);
    }

    /** Current immutable CPU source packet, intended for a later bounded BVH composition step. */
    public static Snapshot snapshot() { return latest; }
    public static boolean directEntityTexturesActive() {
        for (Source source : latest.sources()) if (source.textureId() != null) return true;
        return false;
    }

    static List<GeometryReflectionEntityTextureArray.Material> selectedMaterials(Snapshot snapshot) {
        if (snapshot == null) return List.of();
        java.util.TreeMap<Integer, GeometryReflectionEntityTextureArray.Material> selected = new java.util.TreeMap<>();
        for (Source source : snapshot.sources()) {
            if (source.textureId() == null || source.materialSlot() < 0) continue;
            selected.putIfAbsent(source.materialSlot(), source.material());
        }
        return List.copyOf(selected.values());
    }

    /**
     * Drop cached model coordinates and atlas UVs at a renderer/resource rebuild boundary.
     * The next frame starts with no retained owners and repopulates from fresh submissions.
     */
    public static void invalidateForReload() {
        CURRENT.remove();
        PENDING_ADMISSION.clear();
        frame = null;
        RETAINED.clear();
        sourceWorld = null;
        textureResourceGeneration++;
        latest = SOURCE_CACHE.update(null, ++nextFrame, List.of(), 0, 0);
        GeometryReflectionScene.global().modelSources(latest);
    }

    /** Immediate client lifecycle hook; the frame-end owner check remains a bounded fallback. */
    public static void invalidateEntity(Entity entity) {
        if (entity != null && entity.level() instanceof ClientLevel level)
            invalidateOwner(level, entity.getUUID(), "entity:");
    }

    private static void invalidateOwner(Object world, Object token, String kindPrefix) {
        if (sourceWorld != world) return;
        boolean removed = RETAINED.keySet().removeIf(key -> key.world == world
                && key.token.equals(token) && key.kind.startsWith(kindPrefix));
        if (frame != null) frame.owners.keySet().removeIf(key -> key.world == world
                && key.token.equals(token) && key.kind.startsWith(kindPrefix));
        if (!removed) return;
        // Preserve the last published visible packet minus this owner. Rebuilding from RETAINED
        // would resurrect world-space meshes for entities that have since gone offscreen.
        List<Source> sources = GeometryReflectionModelSourceCache.withoutOwner(
                latest.worldIdentity() == sourceWorld ? latest.sources() : List.of(), token.toString(), kindPrefix);
        latest = SOURCE_CACHE.update(sourceWorld, ++nextFrame, sources, 0, 0);
        GeometryReflectionScene.global().modelSources(latest);
    }

    private static void pruneExpiredOwners(Object world, long currentFrame) {
        for (var iterator = RETAINED.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            if (entry.getKey().world == world
                    && GeometryReflectionModelSourceCache.offscreenRetentionExpired(
                            currentFrame, entry.getValue().lastSeenFrame)) {
                iterator.remove();
            }
        }
    }

    private static boolean ownerExists(Object world, OwnerKey owner) {
        if (!(world instanceof ClientLevel level)) return false;
        if (owner.token instanceof UUID uuid && owner.kind.startsWith("entity:")) {
            var player = Minecraft.getInstance().player;
            Entity entity = player != null && player.getUUID().equals(uuid) ? player : level.getEntity(uuid);
            return entity != null && !entity.isRemoved() && entity.level() == level
                    && !entity.isInvisible() && !entity.isSpectator()
                    && entity.getUUID().equals(uuid)
                    && owner.kind.equals("entity:" + entity.getType().toShortString());
        }
        return false;
    }

    /** Called at ModelFeatureRenderer.prepareModel HEAD. */
    public static void beginModel(ModelFeatureRenderer.Submit<?> submit) {
        FrameCapture current = frame;
        String diagnosticKind = OWNER_ADMISSION_DIAGNOSTICS ? diagnosticKind(submit.state()) : null;
        if (current == null || !enabled()) {
            if (diagnosticKind != null) diagnosticOnce(diagnosticKind, "model-no-frame",
                    "event=model_admission kind=" + diagnosticKind + " result=unavailable reason=no_active_capture_frame");
            return;
        }
        CURRENT.remove();
        OwnerDescription owner = describe(submit.state());
        if (owner == null || owner.world != current.world) {
            if (diagnosticKind != null) diagnosticOnce(diagnosticKind, "model-owner-missing",
                    "event=model_admission kind=" + diagnosticKind + " result=rejected reason=owner_description_missing");
            return;
        }
        boolean admitted = current.admission.admits((UUID) owner.token);
        if (OWNER_ADMISSION_DIAGNOSTICS && diagnosticOwner(owner)) {
            diagnosticOnce(diagnosticKind, "model-admission",
                    "event=model_admission kind=" + diagnosticKind + " owner=" + owner.token
                            + " result=" + (admitted ? "admitted" : "rejected")
                            + " selected_count=" + current.admission.selected().size());
        }
        if (!admitted) return;
        if ((submit.tintedColor() >>> 24) != 255) return;
        AvatarRenderState avatar = submit.state() instanceof AvatarRenderState value ? value : null;
        Material material = submit.sheetedDecalPose() == null
                ? resolveMaterial(submit.renderType(), submit.sprite(), owner, avatar != null)
                : rejectMaterial(owner, "sheeted_decal_pose", submit.renderType(), null, "");
        if (material == null) return;
        // Armor/cape may be prepared first in another phase. Reserve avatar geometry for its actual skin.
        if (avatar != null && !avatar.skin.body().texturePath().toString().equals(material.textureId())) return;
        FrameOwner captured = current.owner(owner);
        if (captured == null || captured.exceededBudget) return;
        if (captured.modelsSeen >= MAX_MODELS_PER_OWNER) {
            if (current.dynamicModels) captured.exceededBudget = true;
            return;
        }
        if (!current.dynamicModels) {
            if (captured.legacyMaterial == null) captured.legacyMaterial = material;
            else if (!captured.legacyMaterial.equals(material)) return;
        }
        captured.modelsSeen++;

        Vec3 camera = current.camera;
        int sectionX = SectionPos.blockToSectionCoord(owner.x);
        int sectionY = SectionPos.blockToSectionCoord(owner.y);
        int sectionZ = SectionPos.blockToSectionCoord(owner.z);
        int sourceFlags = submit.renderType().pipeline() == RenderPipelines.ENTITY_CUTOUT_CULL
                ? ChestReflectionBindingAbi.CULL_FLAG : 0;
        int atlasFlags = material.textureId() == null ? 0 : ChestReflectionBindingAbi.ATLAS_FLAG;
        float alphaCutoff = submit.renderType().pipeline() == RenderPipelines.ENTITY_CUTOUT_CULL
                || submit.renderType().pipeline() == RenderPipelines.ENTITY_CUTOUT
                || submit.renderType().pipeline() == RenderPipelines.ENTITY_CUTOUT_Z_OFFSET
                || submit.renderType().pipeline() == RenderPipelines.ENTITY_TRANSLUCENT ? .1f : 0f;
        CURRENT.set(new NodeCapture(current, captured, material, sectionX, sectionY, sectionZ,
                camera.x, camera.y, camera.z, sourceFlags | atlasFlags, alphaCutoff));
    }

    /** Wrap before sprite mapping when present, otherwise at the final model consumer call. */
    public static VertexConsumer wrap(VertexConsumer delegate) {
        if (frame == null) return delegate;
        NodeCapture capture = CURRENT.get();
        if (capture == null || capture.consumerWrapped) return delegate;
        capture.consumerWrapped = true;
        return CaptureFactoryHolder.FACTORY.create(delegate, capture);
    }

    /** Called at ModelFeatureRenderer.prepareModel RETURN. */
    public static void endModel() {
        if (frame == null) return;
        NodeCapture capture = CURRENT.get();
        CURRENT.remove();
        if (capture == null) return;
        if (capture.sink == null) return; // The model used a supported material but emitted no vertices.
        List<float[]> emitted = capture.sink.finish();
        if (emitted == null) {
            if (capture.frame.dynamicModels && capture.sink.exceededBudget) capture.owner.exceededBudget = true;
            return;
        }
        int frameTriangles = capture.frame.trianglesCaptured + emitted.size();
        int ownerTriangles = capture.owner.triangleCount + emitted.size();
        if (ownerTriangles > MAX_TRIANGLES_PER_OWNER
                || (!capture.frame.dynamicModels && frameTriangles > MAX_TRIANGLES_PER_FRAME)) {
            if (capture.frame.dynamicModels) capture.owner.exceededBudget = true;
            else capture.frame.budgetDrops++;
            return;
        }
        capture.frame.trianglesCaptured = frameTriangles;
        capture.owner.triangleCount = ownerTriangles;
        // The sink belongs to this completed node. Transfer its list only after all budget checks.
        List<float[]> existing = capture.owner.parts.putIfAbsent(capture.material, emitted);
        if (existing != null) existing.addAll(emitted);
    }

    private static Material resolveMaterial(RenderType type, TextureAtlasSprite sprite, OwnerDescription owner, boolean avatar) {
        if (type == null) return rejectMaterial(owner, "missing_render_type", type, null, "");
        RenderPipeline pipeline = type.pipeline();
        if (!supportedEntityPipeline(type, avatar))
            return rejectMaterial(owner, "unsupported_pipeline", type, null, "");
        Identifier textureId;
        if (sprite != null) {
            Identifier atlas = sprite.atlasLocation();
            if (!atlas.equals(TextureAtlas.LOCATION_BLOCKS))
                return rejectMaterial(owner, "sprite_not_block_atlas", type, atlas, "");
            textureId = atlas;
        } else {
            Object setup = ((RenderTypeStateAccessor)(Object)type).metallum$getRenderSetup();
            Map<String, ?> textures = ((RenderSetupTexturesAccessor)setup).metallum$getTextures();
            if (textures.size() != 1) return rejectMaterial(owner, "texture_binding_count", type, null, "count=" + textures.size());
            Object binding = textures.get("Sampler0");
            if (binding == null) return rejectMaterial(owner, "missing_sampler0_binding", type, null, "");
            RenderSetupTextureBindingAccessor textureBinding = (RenderSetupTextureBindingAccessor)binding;
            textureId = textureBinding.metallum$getLocation();
            if (textureId.equals(TextureAtlas.LOCATION_BLOCKS))
                return new Material(TextureAtlas.LOCATION_BLOCKS.toString(), null, 0, 0);
            try {
                AbstractTexture texture = Minecraft.getInstance().getTextureManager().getTexture(textureId);
                var declaredSampler = textureBinding.metallum$getSampler().get();
                var textureSampler = texture.getSampler();
                String declaredKey = declaredSampler == null ? null : samplerKey(declaredSampler);
                String textureKey = samplerKey(textureSampler);
                boolean identityEqual = declaredSampler == textureSampler;
                boolean descriptorEqual = declaredKey != null && declaredKey.equals(textureKey);
                boolean descriptorCompatible = GeometryReflectionModelMaterialPolicy
                        .compatibleSamplerDescriptors(declaredKey, textureKey);
                String relationDetail = "";
                if (OWNER_ADMISSION_DIAGNOSTICS && diagnosticOwner(owner)) {
                    relationDetail = "identity_equal=" + identityEqual + " descriptor_equal=" + descriptorEqual
                            + " descriptor_compatible=" + descriptorCompatible
                            + " declared_descriptor=" + declaredKey + " texture_descriptor=" + textureKey;
                    diagnosticOnce(owner.kind, "sampler-relation",
                            "event=sampler_relation kind=" + owner.kind + " owner=" + owner.token
                                    + " texture=" + textureId + " declared_null=" + (declaredSampler == null)
                                    + " texture_sampler_null=" + (textureSampler == null) + " " + relationDetail);
                }
                if (textureSampler == null || textureKey == null
                        || (declaredSampler != null && declaredKey == null) || !descriptorCompatible) {
                    String reason = textureSampler == null ? "texture_sampler_null"
                            : textureKey == null ? "texture_sampler_descriptor_unavailable"
                            : declaredSampler != null && declaredKey == null
                                    ? "declared_sampler_descriptor_unavailable" : "sampler_descriptor_mismatch";
                    return rejectMaterial(owner, reason, type, textureId, relationDetail);
                }
            } catch (RuntimeException unavailable) {
                return rejectMaterial(owner, "sampler_lookup_exception", type, textureId,
                        "exception=" + unavailable.getClass().getSimpleName());
            }
        }
        if (textureId.equals(TextureAtlas.LOCATION_BLOCKS))
            return new Material(TextureAtlas.LOCATION_BLOCKS.toString(), null, 0, 0);
        try {
            AbstractTexture texture = Minecraft.getInstance().getTextureManager().getTexture(textureId);
            GpuTexture gpuTexture = texture.getTexture();
            if (gpuTexture == null || gpuTexture.isClosed()
                    || gpuTexture.getFormat() != GpuFormat.RGBA8_UNORM
                    || !GeometryReflectionModelMaterialPolicy.supports(gpuTexture.getWidth(0), gpuTexture.getHeight(0)))
                return rejectMaterial(owner, "gpu_texture_ineligible", type, textureId,
                        "texture_null=" + (gpuTexture == null)
                                + " closed=" + (gpuTexture != null && gpuTexture.isClosed())
                                + " format=" + (gpuTexture == null ? "null" : gpuTexture.getFormat())
                                + " size=" + (gpuTexture == null ? "null" : gpuTexture.getWidth(0) + "x" + gpuTexture.getHeight(0)));
            var sampler = texture.getSampler();
            if (sampler == null) return rejectMaterial(owner, "texture_sampler_null", type, textureId, "");
            String samplerDescriptor = samplerKey(sampler);
            if (samplerDescriptor == null) return rejectMaterial(owner, "sampler_descriptor_unavailable", type, textureId, "");
            if (OWNER_ADMISSION_DIAGNOSTICS && diagnosticOwner(owner)) {
                diagnosticOnce(owner.kind, "material-accepted", "event=material_resolution kind=" + owner.kind
                        + " result=accepted pipeline=" + pipeline + " texture=" + textureId
                        + " sampler_descriptor=" + samplerDescriptor);
            }
            return new Material("entity", textureId.toString(), gpuTexture.getWidth(0), gpuTexture.getHeight(0),
                    gpuTexture.getMipLevels(), samplerDescriptor, textureResourceGeneration, gpuTexture);
        } catch (RuntimeException unavailable) {
            return rejectMaterial(owner, "texture_lookup_exception", type, textureId,
                    "exception=" + unavailable.getClass().getSimpleName());
        }
    }

    private static Material rejectMaterial(OwnerDescription owner, String reason, RenderType type,
            Identifier textureId, String detail) {
        if (OWNER_ADMISSION_DIAGNOSTICS && diagnosticOwner(owner)) {
            diagnosticOnce(owner.kind, "material-reject-" + reason,
                    "event=material_resolution kind=" + owner.kind + " result=rejected reason=" + reason
                            + " pipeline=" + pipelineName(type) + " texture=" + textureId + " detail=" + detail);
        }
        return null;
    }

    private static boolean supportedEntityPipeline(RenderType type, boolean avatar) {
        if (type == null) return false;
        RenderPipeline pipeline = type.pipeline();
        return pipeline == RenderPipelines.ENTITY_SOLID
                || pipeline == RenderPipelines.ENTITY_CUTOUT_CULL
                || pipeline == RenderPipelines.ENTITY_CUTOUT
                || pipeline == RenderPipelines.ENTITY_CUTOUT_Z_OFFSET
                // The vanilla player skin uses entityTranslucent for its outer layer.
                // Capture only its opaque/cutout representation, not blended effects.
                || avatar && pipeline == RenderPipelines.ENTITY_TRANSLUCENT;
    }

    private static boolean hidden(EntityRenderState state) {
        return state.isInvisible || state instanceof AvatarRenderState avatar && avatar.isSpectator;
    }

    private static OwnerDescription describe(Object state) {
        Minecraft minecraft = Minecraft.getInstance();
        Object world = minecraft.level;
        if (world == null) return null;
        if (state instanceof EntityRenderState entity) {
            UUID uuid = ((EntityRenderStateAccessor)(Object)entity).metallum$getUuid();
            if (uuid == null || hidden(entity) || entity.entityType == null || !finite3(entity.x, entity.y, entity.z)) return null;
            long section = SectionPos.asLong(SectionPos.blockToSectionCoord(entity.x),
                    SectionPos.blockToSectionCoord(entity.y), SectionPos.blockToSectionCoord(entity.z));
            return new OwnerDescription(world, uuid, "entity:" + entity.entityType.toShortString(),
                    entity.x, entity.y, entity.z, section);
        }
        return null;
    }

    private static boolean isLocalPlayer(OwnerDescription owner) {
        Minecraft minecraft = Minecraft.getInstance();
        return minecraft.player != null && owner.world == minecraft.level
                && minecraft.player.getUUID().equals(owner.token);
    }

    private static UUID localPlayerId() {
        var player = Minecraft.getInstance().player;
        return player == null ? null : player.getUUID();
    }

    private static boolean finite3(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z);
    }

    static String samplerKey(com.mojang.blaze3d.textures.GpuSampler sampler) {
        if (sampler == null) return null;
        String metalKey = MetalDevice.geometryReflectionSamplerKey(sampler);
        if (metalKey != null) return metalKey;
        try {
            // RenderSetup may supply a backend-neutral sampler. Compare its full public state
            // with the Metal texture sampler; entity color sampling uses compare mode Never.
            var maxLod = sampler.getMaxLod();
            boolean temporalMipBiasEligible = maxLod.orElse(1000.0) > 0.25;
            return sampler.getAddressModeU() + "/" + sampler.getAddressModeV() + "/"
                    + sampler.getMinFilter() + "/" + sampler.getMagFilter() + "/"
                    + sampler.getMaxAnisotropy() + "/" + (maxLod.isPresent()
                            ? Double.toHexString(maxLod.getAsDouble()) : "unbounded")
                    + "/Never/temporalMipBias=" + temporalMipBiasEligible;
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    public static final class Source {
        private final String owner, kind, atlas;
        private final long sectionKey, capturedFrame;
        private final float[][] triangleData;
        private final String textureId;
        private final int textureWidth, textureHeight, textureMipLevels, materialSlot;
        private final String samplerKey;
        private final long resourceGeneration;
        private final Object textureIdentity;
        private final boolean localPlayer;
        Source(String owner, String kind, long sectionKey, String atlas,
                long capturedFrame, float[][] triangleData) {
            this(owner, kind, sectionKey, atlas, capturedFrame, triangleData, null, 0, 0, -1);
        }
        Source(String owner, String kind, long sectionKey, String atlas, long capturedFrame,
                float[][] triangleData, String textureId, int textureWidth, int textureHeight, int materialSlot) {
            this(owner, kind, sectionKey, atlas, capturedFrame, triangleData, textureId, textureWidth,
                    textureHeight, 1, "", 0L, textureId, materialSlot);
        }
        Source(String owner, String kind, long sectionKey, String atlas, long capturedFrame,
                float[][] triangleData, String textureId, int textureWidth, int textureHeight,
                int textureMipLevels, String samplerKey, long resourceGeneration, Object textureIdentity, int materialSlot) {
            this(owner, kind, sectionKey, atlas, capturedFrame, triangleData, textureId, textureWidth, textureHeight,
                    textureMipLevels, samplerKey, resourceGeneration, textureIdentity, materialSlot, false);
        }
        private Source(String owner, String kind, long sectionKey, String atlas, long capturedFrame,
                float[][] triangleData, String textureId, int textureWidth, int textureHeight,
                int textureMipLevels, String samplerKey, long resourceGeneration, Object textureIdentity,
                int materialSlot, boolean localPlayer) {
            this.owner = owner; this.kind = kind; this.sectionKey = sectionKey; this.atlas = atlas;
            this.capturedFrame = capturedFrame; this.triangleData = triangleData;
            this.textureId = textureId; this.textureWidth = textureWidth; this.textureHeight = textureHeight;
            this.textureMipLevels = textureMipLevels; this.samplerKey = samplerKey;
            this.resourceGeneration = resourceGeneration; this.textureIdentity = textureIdentity;
            this.materialSlot = materialSlot;
            this.localPlayer = localPlayer;
        }
        boolean localPlayer() { return localPlayer; }
        public String owner() { return owner; }
        public String kind() { return kind; }
        public long sectionKey() { return sectionKey; }
        public String atlas() { return atlas; }
        public String textureId() { return textureId; }
        public int textureWidth() { return textureWidth; }
        public int textureHeight() { return textureHeight; }
        public int textureMipLevels() { return textureMipLevels; }
        public String samplerKey() { return samplerKey; }
        public long resourceGeneration() { return resourceGeneration; }
        public Object textureIdentity() { return textureIdentity; }
        public int materialSlot() { return materialSlot; }
        GeometryReflectionEntityTextureArray.Material material() {
            return new GeometryReflectionEntityTextureArray.Material(textureId, textureWidth, textureHeight,
                    textureMipLevels, samplerKey, resourceGeneration, textureIdentity == null ? textureId : textureIdentity);
        }
        public long capturedFrame() { return capturedFrame; }
        public int triangleCount() { return triangleData.length; }
        public float[][] triangleData() { return deepCopy(triangleData); }
        /** Read-only input to a synchronous BVH build. Offset and material are applied to the output only. */
        GeometryReflectionBvh.SourceMesh dynamicMesh(int dx, int dy, int dz, int layer) {
            if (layer >= GeometryReflectionEntityTextureArray.MAX_LAYERS) return null;
            if ("entity".equals(atlas)) {
                if (layer < 0) return null;
            } else if (TextureAtlas.LOCATION_BLOCKS.toString().equals(atlas)) {
                layer = -1;
            } else return null;
            for (float[] row : triangleData) {
                if (!GeometryReflectionModelSourceCompiler.validTriangle(row)) return null;
            }
            return new GeometryReflectionBvh.SourceMesh(triangleData, dx, dy, dz,
                    GeometryReflectionModelSourceCompiler.modelFlags(this), layer);
        }
        Source withMaterialSlot(int slot) {
            return new Source(owner, kind, sectionKey, atlas, capturedFrame, triangleData,
                    textureId, textureWidth, textureHeight, textureMipLevels, samplerKey,
                    resourceGeneration, textureIdentity, slot, localPlayer);
        }
        Source asLocalPlayer() {
            return new Source(owner, kind, sectionKey, atlas, capturedFrame, triangleData,
                    textureId, textureWidth, textureHeight, textureMipLevels, samplerKey,
                    resourceGeneration, textureIdentity, materialSlot, true);
        }
        private static float[][] deepCopy(float[][] source) {
            float[][] copy = new float[source.length][];
            for (int i = 0; i < source.length; i++) copy[i] = source[i].clone();
            return copy;
        }
    }

    public record Snapshot(long frame, Object worldIdentity, List<Source> sources, int triangles,
            int unsupportedOwners, int budgetDrops, long revision) {
        public Snapshot { sources = List.copyOf(sources); }
    }

    private record OwnerDescription(Object world, Object token, String kind,
            double x, double y, double z, long sectionKey) { }

    private record Material(String atlas, String textureId, int width, int height, int mipLevels,
            String samplerKey, long resourceGeneration, Object textureIdentity) {
        Material(String atlas, String textureId, int width, int height) {
            this(atlas, textureId, width, height, 1, "", 0L, null);
        }

        @Override public boolean equals(Object other) {
            return other instanceof Material material && atlas.equals(material.atlas)
                    && java.util.Objects.equals(textureId, material.textureId)
                    && width == material.width && height == material.height && mipLevels == material.mipLevels
                    && samplerKey.equals(material.samplerKey) && resourceGeneration == material.resourceGeneration
                    && textureIdentity == material.textureIdentity;
        }

        @Override public int hashCode() {
            return java.util.Objects.hash(atlas, textureId, width, height, mipLevels, samplerKey,
                    resourceGeneration, System.identityHashCode(textureIdentity));
        }
    }

    private static final class OwnerKey {
        final Object world;
        final Object token;
        final String kind;
        OwnerKey(OwnerDescription description) {
            world = description.world; token = description.token; kind = description.kind;
        }
        @Override public boolean equals(Object other) {
            return other instanceof OwnerKey key && world == key.world
                    && token.equals(key.token) && kind.equals(key.kind);
        }
        @Override public int hashCode() {
            return 31 * (31 * System.identityHashCode(world) + token.hashCode()) + kind.hashCode();
        }
    }

    private static final class FrameCapture {
        final long frame;
        final Object world;
        final Vec3 camera;
        final boolean dynamicModels = GeometryReflectionDynamicModels.active();
        final UUID localPlayerId;
        final GeometryReflectionOwnerAdmission.Frame admission;
        final LinkedHashMap<OwnerKey, FrameOwner> owners = new LinkedHashMap<>();
        boolean isolatedPose;
        int trianglesCaptured, unsupportedOwners, budgetDrops;
        FrameCapture(long frame, Object world, Vec3 camera, GeometryReflectionOwnerAdmission.Frame admission) {
            this.frame = frame; this.world = world; this.camera = camera; this.admission = admission;
            this.localPlayerId = localPlayerId();
        }
        FrameOwner owner(OwnerDescription description) {
            OwnerKey key = new OwnerKey(description);
            FrameOwner existing = owners.get(key);
            if (existing != null) return existing;
            if (owners.size() >= capturedOwnerLimit()) { budgetDrops++; return null; }
            FrameOwner created = new FrameOwner(key, description);
            owners.put(key, created);
            return created;
        }
    }

    private static final class FrameOwner {
        final OwnerKey key;
        final String sourceId;
        final String kind;
        final long sectionKey;
        final Map<Material, List<float[]>> parts = new LinkedHashMap<>();
        Material legacyMaterial;
        boolean exceededBudget;
        int triangleCount;
        int modelsSeen;
        FrameOwner(OwnerKey key, OwnerDescription description) {
            this.key = key;
            this.sourceId = description.token.toString();
            this.kind = description.kind;
            this.sectionKey = description.sectionKey;
        }
    }

    private static final class RetainedOwner {
        final OwnerKey key;
        final String sourceId;
        final long lastSeenFrame;
        final int triangleCount;
        final Map<Material, Source> parts = new LinkedHashMap<>();
        boolean materialsReady;

        RetainedOwner(FrameOwner captured, RetainedOwner previous, long frame) {
            key = captured.key;
            sourceId = captured.sourceId;
            lastSeenFrame = frame;
            triangleCount = captured.triangleCount;
            for (var entry : captured.parts.entrySet()) {
                Material material = entry.getKey();
                List<float[]> triangles = entry.getValue();
                Source source = previous == null ? null : previous.parts.get(material);
                if (source == null || source.sectionKey != captured.sectionKey || !sameTriangles(source, triangles)) {
                    source = new Source(sourceId, captured.kind, captured.sectionKey, material.atlas(), frame,
                            triangles.toArray(float[][]::new), material.textureId(), material.width(), material.height(),
                            material.mipLevels(), material.samplerKey(), material.resourceGeneration(),
                            material.textureIdentity(), -1);
                }
                parts.put(material, source);
            }
        }

        private static boolean sameTriangles(Source previous, List<float[]> current) {
            if (previous.triangleCount() != current.size()) return false;
            for (int i = 0; i < current.size(); i++) {
                if (!Arrays.equals(previous.triangleData[i], current.get(i))) return false;
            }
            return true;
        }

        List<GeometryReflectionEntityTextureArray.Material> directMaterials() {
            return parts.values().stream().filter(source -> source.textureId() != null).map(Source::material).toList();
        }
    }

    private static void assignMaterialSlots(List<RetainedOwner> visibleOwners, FrameCapture current) {
        UUID localPlayerId = current.localPlayerId;
        List<RetainedOwner> priority = visibleOwners;
        if (current.dynamicModels) {
            Map<Object, RetainedOwner> byOwner = new LinkedHashMap<>();
            for (RetainedOwner owner : visibleOwners) byOwner.put(owner.key.token, owner);
            priority = current.admission.selected().stream()
                    .map(candidate -> byOwner.get(candidate.owner())).filter(java.util.Objects::nonNull).toList();
        }
        List<GeometryReflectionEntityTextureArray.OwnerBudget> ownerBudgets = new ArrayList<>();
        String preferredTextureId = null;
        for (RetainedOwner owner : priority) {
            var direct = owner.directMaterials();
            if (!direct.isEmpty() && owner.key.token.equals(localPlayerId)) preferredTextureId = direct.getFirst().textureId();
            ownerBudgets.add(new GeometryReflectionEntityTextureArray.OwnerBudget(direct, owner.triangleCount));
        }
        List<GeometryReflectionEntityTextureArray.Material> selected;
        if (current.dynamicModels) {
            var selection = GeometryReflectionEntityTextureArray.selectDynamicOwners(ownerBudgets, preferredTextureId);
            selected = selection.materials();
            for (int i = 0; i < priority.size(); i++) {
                var owner = priority.get(i);
                owner.materialsReady = (selection.ownerMask() & (1 << i)) != 0;
                if (!owner.materialsReady) current.budgetDrops++;
            }
        } else {
            selected = GeometryReflectionEntityTextureArray.select(ownerBudgets.stream()
                            .flatMap(owner -> owner.materials().stream()).toList(),
                    entityTextureArrayEnabled() ? GeometryReflectionEntityTextureArray.LEGACY_MAX_LAYERS : 1,
                    preferredTextureId);
            for (var owner : visibleOwners) owner.materialsReady = true;
        }
        for (RetainedOwner owner : visibleOwners) {
            if (!owner.materialsReady) continue;
            for (var entry : owner.parts.entrySet()) {
                Source source = entry.getValue();
                if (source.textureId() != null) {
                    int slot = GeometryReflectionEntityTextureArray.materialLayer(selected, source.material());
                    if (slot < 0) owner.materialsReady = false;
                    if (source.materialSlot() != slot) source = source.withMaterialSlot(slot);
                }
                if (!source.localPlayer() && owner.key.token.equals(localPlayerId)) {
                    source = source.asLocalPlayer();
                }
                entry.setValue(source);
            }
        }
    }

    public static final class NodeCapture {
        final FrameCapture frame;
        final FrameOwner owner;
        final Material material;
        final int sectionX, sectionY, sectionZ, flags;
        final double cameraX, cameraY, cameraZ;
        final float alphaCutoff;
        boolean consumerWrapped;
        TriangleSink sink;
        NodeCapture(FrameCapture frame, FrameOwner owner, Material material, int sectionX, int sectionY, int sectionZ,
                double cameraX, double cameraY, double cameraZ, int flags, float alphaCutoff) {
            this.frame = frame; this.owner = owner; this.material = material; this.sectionX = sectionX; this.sectionY = sectionY;
            this.sectionZ = sectionZ; this.cameraX = cameraX; this.cameraY = cameraY; this.cameraZ = cameraZ;
            this.flags = flags; this.alphaCutoff = alphaCutoff;
        }
    }

    @FunctionalInterface
    public interface CaptureFactory {
        CapturingConsumer create(VertexConsumer delegate, NodeCapture capture);
    }

    private static final class CaptureFactoryHolder {
        private static final CaptureFactory FACTORY = load();

        private static CaptureFactory load() {
            FabricLoader loader = FabricLoader.getInstance();
            if (!loader.isModLoaded("sodium")) return CapturingConsumer::new;
            return loader.getEntrypoints("metallum:reflection_vertex_capture", CaptureFactory.class)
                    .stream().findFirst().orElse(CapturingConsumer::new);
        }
    }

    public static class CapturingConsumer implements VertexConsumer {
        private final VertexConsumer delegate;
        private final NodeCapture capture;
        protected CapturingConsumer(VertexConsumer delegate, NodeCapture capture) {
            this.delegate = delegate; this.capture = capture;
            if (capture.sink == null) capture.sink = new TriangleSink(capture);
        }
        protected final VertexConsumer forwardingDelegate() {
            return delegate == DISCARD_VERTICES ? null : delegate;
        }

        protected final void capturePackedVertices(long pointer, int count, VertexFormat format) {
            TriangleSink sink = capture.sink;
            if (!sink.acceptsPackedVertices(count)) return;
            // Decode before forwarding: a delegate may consume or rewrite the supplied buffer.
            // Validate the actual semantic formats before interpreting any offsets.
            VertexFormatElement position = format.getElement("Position");
            VertexFormatElement color = format.getElement("Color");
            VertexFormatElement uv = format.getElement("UV0");
            VertexFormatElement light = format.getElement("UV2");
            if (position != null && position.format() == GpuFormat.RGB32_FLOAT
                    && color != null && color.format() == GpuFormat.RGBA8_UNORM
                    && uv != null && uv.format() == GpuFormat.RG32_FLOAT
                    && light != null && light.format() == GpuFormat.RG16_SINT) {
                for (int i = 0; i < count && !sink.failed; i++) {
                    long vertex = pointer + (long) i * format.getVertexSize();
                    long p = vertex + position.offset(), c = vertex + color.offset();
                    long t = vertex + uv.offset(), l = vertex + light.offset();
                    sink.addVertex(MemoryUtil.memGetFloat(p), MemoryUtil.memGetFloat(p + 4),
                            MemoryUtil.memGetFloat(p + 8));
                    int r = Byte.toUnsignedInt(MemoryUtil.memGetByte(c));
                    int g = Byte.toUnsignedInt(MemoryUtil.memGetByte(c + 1));
                    int b = Byte.toUnsignedInt(MemoryUtil.memGetByte(c + 2));
                    int a = Byte.toUnsignedInt(MemoryUtil.memGetByte(c + 3));
                    sink.setColor(a << 24 | r << 16 | g << 8 | b);
                    sink.setUv(MemoryUtil.memGetFloat(t), MemoryUtil.memGetFloat(t + 4));
                    sink.setUv2(Short.toUnsignedInt(MemoryUtil.memGetShort(l)),
                            Short.toUnsignedInt(MemoryUtil.memGetShort(l + 2)));
                }
            } else {
                // Never interpret an unfamiliar layout as ENTITY or publish partial geometry.
                sink.failed = true;
            }
        }
        @Override public VertexConsumer addVertex(float x, float y, float z) {
            delegate.addVertex(x, y, z); capture.sink.addVertex(x, y, z); return this;
        }
        @Override public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            delegate.setColor(red, green, blue, alpha); capture.sink.setColor(alpha << 24 | red << 16 | green << 8 | blue); return this;
        }
        @Override public VertexConsumer setColor(int argb) {
            delegate.setColor(argb); capture.sink.setColor(argb); return this;
        }
        @Override public VertexConsumer setUv(float u, float v) {
            delegate.setUv(u, v); capture.sink.setUv(u, v); return this;
        }
        @Override public VertexConsumer setUv1(int u, int v) { delegate.setUv1(u, v); return this; }
        @Override public VertexConsumer setUv2(int u, int v) {
            delegate.setUv2(u, v); capture.sink.setUv2(u, v); return this;
        }
        @Override public VertexConsumer setNormal(float x, float y, float z) {
            delegate.setNormal(x, y, z); capture.sink.setNormal(x, y, z); return this;
        }
        @Override public VertexConsumer setLineWidth(float width) { delegate.setLineWidth(width); return this; }
    }

    private static final class TriangleSink {
        private static final int[][] QUAD_TRIANGLES = {{0, 1, 2}, {2, 3, 0}};
        private final NodeCapture capture;
        private final float[][] quad = new float[4][13];
        private final List<float[]> triangles;
        private final Source previous;
        private final int partOffset;
        private float[] scratch;
        private int vertices;
        private boolean failed;
        private boolean exceededBudget;
        TriangleSink(NodeCapture capture) {
            this.capture = capture;
            RetainedOwner retained = capture.owner == null ? null : RETAINED.get(capture.owner.key);
            previous = retained == null ? null : retained.parts.get(capture.material);
            partOffset = previous == null ? 0 : capture.owner.parts.getOrDefault(capture.material, List.of()).size();
            int remaining = previous == null ? 0 : previous.triangleCount() - partOffset;
            triangles = remaining > 0 ? new ArrayList<>(Math.min(remaining, 256)) : new ArrayList<>();
        }
        boolean acceptsPackedVertices(int count) {
            if (failed) return false;
            if (count > (MAX_TRIANGLES_PER_MODEL / 2) * 4 - vertices) {
                failBudget();
                return false;
            }
            return true;
        }
        private void failBudget() {
            failed = true;
            exceededBudget = true;
        }
        void addVertex(float x, float y, float z) {
            if (failed) return;
            if ((vertices & 3) == 0 && vertices > 0) finishQuad();
            if (failed) return;
            if (triangles.size() >= MAX_TRIANGLES_PER_MODEL) {
                failBudget();
                return;
            }
            float[] vertex = quad[vertices & 3];
            Arrays.fill(vertex, 0f);
            vertex[0] = (float)(x + capture.cameraX - capture.sectionX * 16.0);
            vertex[1] = (float)(y + capture.cameraY - capture.sectionY * 16.0);
            vertex[2] = (float)(z + capture.cameraZ - capture.sectionZ * 16.0);
            vertices++;
        }
        void setColor(int argb) {
            if (failed) return;
            float[] vertex = current();
            vertex[5] = linear(((argb >>> 16) & 255) / 255f);
            vertex[6] = linear(((argb >>> 8) & 255) / 255f);
            vertex[7] = linear((argb & 255) / 255f);
            if ((argb >>> 24) != 255) failed = true;
        }
        void setUv(float u, float v) {
            if (failed) return;
            float[] vertex = current();
            vertex[3] = u;
            vertex[4] = v;
        }
        void setUv2(int block, int sky) {
            if (failed) return;
            float[] vertex = current();
            vertex[8] = block / 256f;
            vertex[9] = sky / 256f;
        }
        void setNormal(float x, float y, float z) {
            if (failed) return;
            float[] vertex = current();
            vertex[10] = x;
            vertex[11] = y;
            vertex[12] = z;
        }
        private float[] current() {
            if (vertices == 0) { failed = true; return quad[0]; }
            return quad[(vertices - 1) & 3];
        }
        private void finishQuad() {
            if ((vertices & 3) != 0) { failed = true; return; }
            for (int[] indices : QUAD_TRIANGLES) {
                float[] triangle = scratch != null ? scratch : new float[36];
                for (int corner = 0; corner < 3; corner++) {
                    float[] v = quad[indices[corner]];
                    for (int axis = 0; axis < 3; axis++) triangle[corner * 4 + axis] = v[axis];
                    triangle[12 + corner * 4] = v[3]; triangle[13 + corner * 4] = v[4];
                    triangle[14 + corner * 4] = v[8]; triangle[15 + corner * 4] = v[9];
                    triangle[24 + corner * 4] = v[5]; triangle[25 + corner * 4] = v[6];
                    triangle[26 + corner * 4] = v[7];
                    triangle[27 + corner * 4] = capture.flags;
                }
                triangle[3] = capture.alphaCutoff;
                if (!valid(triangle)) {
                    failed = true;
                    return;
                }
                int row = partOffset + triangles.size();
                if (previous != null && row < previous.triangleCount()
                        && Arrays.equals(previous.triangleData[row], triangle)) {
                    // Retained rows are immutable. Reuse only an exact match, even for a partial pose change.
                    triangles.add(previous.triangleData[row]);
                    scratch = triangle;
                } else {
                    triangles.add(triangle);
                    scratch = null;
                }
            }
        }
        private boolean valid(float[] triangle) {
            for (float value : triangle) if (!Float.isFinite(value)) return false;
            for (int corner = 0; corner < 3; corner++) {
                float u = triangle[12 + corner * 4], v = triangle[13 + corner * 4];
                if (u < 0f || u > 1f || v < 0f || v > 1f) return false;
            }
            return true;
        }
        List<float[]> finish() {
            if (failed || vertices == 0 || (vertices & 3) != 0) return null;
            if (triangles.size() < (vertices / 4) * 2) finishQuad();
            if (failed || triangles.isEmpty()) return null;
            return triangles;
        }
        private static float linear(float c) { return c <= .04045f ? c / 12.92f : (float)Math.pow((c + .055f) / 1.055f, 2.4); }
    }
}
