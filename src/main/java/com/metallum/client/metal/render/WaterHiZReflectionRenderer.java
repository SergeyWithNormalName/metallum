package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.lighting.reflection.ReflectionTechnology;
import com.metallum.client.lighting.reflection.WaterReflectionConfig;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionBvh;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionModelCapture;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionScene;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionTerrainPagePublisher.Frame;
import com.metallum.client.lighting.shader.AdvancedDirectLightingShaderPatcher;
import com.metallum.client.renderer.PlanarReflectionLayout;
import com.metallum.client.renderer.terrain.WaterVisibilityProof;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.mtl.MTLRenderCommandEncoder;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import com.metallum.client.renderer.terrain.TerrainProjectionAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.level.material.FogType;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

public final class WaterHiZReflectionRenderer {
    private static WaterVisibilityProof waterVisibilityProof;

    public static void setWaterVisibilityProof(final WaterVisibilityProof proof) {
        waterVisibilityProof = proof;
    }

    private static final int VIEW_BYTES = 256;
    private static MetalDevice owner;
    private static Arena arena;
    private static MemorySegment parameters;
    private static MemorySegment workspace = MemorySegment.NULL;
    private static MemorySegment output = MemorySegment.NULL;
    private static MemorySegment depthPyramid = MemorySegment.NULL;
    private static Matrix4f inverseProjection;
    private static Matrix4f worldFromView;
    private static GeometryReflectionPagedTerrainGpu pageArena;
    private static GeometryReflectionDynamicModelGpu dynamicModels;
    private static Vector3f viewUp;
    private static MetalGpuTexture readyReceiver;
    private static CameraRenderState camera;
    private static int width;
    private static int height;
    private static int receiverWidth;
    private static int receiverHeight;
    private static float readyRange = Float.NaN;
    private static final ReflectionCaptureRetry RETRY = new ReflectionCaptureRetry();
    private static final ReflectionCaptureRetry MODEL_RETRY = new ReflectionCaptureRetry();
    private static int receiverFlags = -1;
    private static int visibleReceivers;
    private static boolean underwater;
    private static boolean requestedLastFrame;

    private WaterHiZReflectionRenderer() {}

    /** The menu may never render another world frame. Drop all references on the level boundary. */
    public static void onLevelClosed() {
        if (waterVisibilityProof != null) waterVisibilityProof.onLevelClosed();
        camera = null;
        readyReceiver = null;
        receiverFlags = -1;
        visibleReceivers = 0;
        underwater = false;
        requestedLastFrame = false;
        // Both geometry caches retire submitted buffers through the owning device.
        if (owner != null) close(owner);
    }

    public static boolean requested() {
        return GeometryReflectionRuntime.hybridRequested();
    }

    public static void beginFrame(CameraRenderState mainCamera) {
        readyReceiver = null;
        boolean selected = requested();
        camera = selected ? mainCamera : null;
        underwater = mainCamera != null && mainCamera.fogType == FogType.WATER;
        receiverFlags = -1;
        if (waterVisibilityProof != null) waterVisibilityProof.beginFrame();
        if (requestedLastFrame && !selected) {
            if (owner != null) close(owner);
            if (!GeometryReflectionRuntime.active()) GeometryReflectionScene.global().suspend();
            RETRY.reset();
            MODEL_RETRY.reset();
        }
        requestedLastFrame = selected;
    }

    /** Glass transmits the sky even if its own reflections are disabled. */
    public static boolean hasVisibleGlass() {
        receivers();
        return (visibleReceivers & WaterVisibilityProof.GLASS) != 0;
    }

    static boolean needsRefractionBackground() {
        receivers();
        return underwater || (visibleReceivers & WaterVisibilityProof.WATER) != 0;
    }

    private static int receivers() {
        if (receiverFlags < 0) {
            boolean allSurfaces = WaterReflectionConfig.areAllSurfacesReflected();
            int possible = allSurfaces ? WaterVisibilityProof.GLASS : 0;
            if (requested()) {
                possible |= WaterVisibilityProof.WATER;
                if (allSurfaces) {
                    var level = Minecraft.getInstance().level;
                    boolean rain = level != null && level.dimensionType().hasSkyLight()
                            && level.getRainLevel(1.0f) > 0.0f;
                    possible |= WaterVisibilityProof.OPAQUE | WaterVisibilityProof.TRANSLUCENT_ICE;
                    if (rain) possible |= WaterVisibilityProof.WETTABLE;
                }
            }
            // Water and glass can transmit the scene even if their reflection rays are disabled.
            int candidates = possible | WaterVisibilityProof.GLASS | WaterVisibilityProof.WATER;
            visibleReceivers = waterVisibilityProof == null ? candidates : waterVisibilityProof.receivers(candidates);
            receiverFlags = visibleReceivers & possible;
        }
        return receiverFlags;
    }

    static boolean provenDry() {
        return (receivers() & WaterVisibilityProof.WATER) == 0;
    }

    static int waterReceiverWidth(int sourceWidth, int sourceHeight, int targetHeight) {
        return targetHeight == (sourceHeight + 1) / 2 ? (sourceWidth + 1) / 2
                : (sourceWidth * targetHeight + sourceHeight - 1) / sourceHeight;
    }

    public static boolean wantsOpaque() {
        return requested() && (receivers() & (WaterVisibilityProof.OPAQUE | WaterVisibilityProof.WETTABLE)) != 0;
    }

    static boolean wantsTranslucentReceivers() {
        return (receivers() & (WaterVisibilityProof.WATER | WaterVisibilityProof.TRANSLUCENT_ICE
                | WaterVisibilityProof.GLASS)) != 0;
    }

    static int visibleReceiverFlags() {
        return receivers();
    }

    static boolean wantsGlassScene() {
        return (receivers() & (WaterVisibilityProof.GLASS | WaterVisibilityProof.TRANSLUCENT_ICE)) != 0;
    }

    static int captureMode() {
        return WaterReflectionConfig.areAllSurfacesReflected() ? 2 : 1;
    }

    static boolean wantsCapture(MetalDevice device) {
        if (!requested() || camera == null || camera.fogType == FogType.WATER
                || visibleReceiverFlags() == 0) return false;
        device.commandEncoder.detachRefusedSignedMetalLabFrame();
        return !device.commandEncoder.hasSignedMetalLabFrame();
    }

    static boolean canCapture(MetalDevice device, int sourceWidth, int sourceHeight) {
        if (!wantsCapture(device)) return false;
        if (owner != null && owner != device) close(owner);
        int mode = captureMode();
        RETRY.updateContext(device, sourceWidth, sourceHeight, mode);
        MODEL_RETRY.updateContext(device, sourceWidth, sourceHeight, mode);
        return RETRY.canAttempt();
    }

    static void resolve(MetalDevice device, RenderTarget scene, RenderTarget receivers) {
        if (scene == null || camera == null
                || !(scene.getColorTexture() instanceof MetalGpuTexture color)
                || !(scene.getDepthTexture() instanceof MetalGpuTexture depth)
                || !(receivers.getColorTexture() instanceof MetalGpuTexture receiver)) return;
        try {
            if (!workspace(device, scene.width, scene.height, receivers.width, receivers.height)) return;
            var commands = device.commandEncoder;
            var technology = GeometryReflectionRuntime.traceTechnology();
            var world = GeometryReflectionScene.global();
            Frame frame = technology.usesGeometry() ? world.terrainPageFrame() : null;
            var minecraft = Minecraft.getInstance();
            var environment = device.sunShadowResourcesForCurrentFrame();
            MemorySegment directory = MemorySegment.NULL;
            MemorySegment pages = MemorySegment.NULL;
            MetalGpuTextureView blocks = null;
            MetalGpuTextureView chests = null;
            MemorySegment modelBuffer = MemorySegment.NULL;
            MetalGpuTexture modelTextures = null;
            MetalGpuSampler modelSampler = null;
            long submit = commands.currentSubmitIndex();
            if (frame != null && frame.worldIdentity() == minecraft.level
                    && frame.atlasEpoch() == world.atlasEpoch() && environment != null && environment.isReady(submit)) {
                blocks = atlas(minecraft, AtlasIds.BLOCKS);
                chests = atlas(minecraft, AtlasIds.CHESTS);
                if (blocks != null && (chests != null || !world.chestAtlasAvailable())) {
                    if (pageArena == null) pageArena = new GeometryReflectionPagedTerrainGpu(device, true);
                    if (pageArena.prepare(frame, submit, commands.completedSubmitIndex())
                            && pageArena.matches(frame, minecraft.level)) {
                        directory = pageArena.pinDirectory(submit);
                        pages = pageArena.arenaHandle();
                        if (chests == null) chests = blocks;
                        if (prepareModels(device, commands, frame)) {
                            modelBuffer = dynamicModels.pin(submit);
                            modelTextures = dynamicModels.texture();
                            modelSampler = dynamicModels.sampler();
                        }
                    }
                }
            }
            float range = signedWorldRange(technology, WaterReflectionConfig.getDistance().blocks());
            packView(frame, range);
            if (!commands.encodeWaterHiZ(workspace, receiver, color, depth, parameters, VIEW_BYTES,
                    wantsOpaque(), !provenDry(), wantsGlassScene(),
                    directory, pages, blocks, chests, modelBuffer, modelTextures,
                    modelSampler, MetalNativeBridge.isNullHandle(directory) ? null : environment)) {
                fail(device, "compute encoder refused its resources", null);
                return;
            }
            RETRY.succeeded();
            readyReceiver = receiver;
            if (readyRange != range) {
                readyRange = range;
                Metallum.LOGGER.info("WATER_REFLECTION_HIZ ready source={}x{} receiver={}x{} technology={} range={}",
                        width, height, receivers.width, receivers.height, technology, Math.abs(range));
            }
        } catch (RuntimeException failure) {
            fail(device, "compute resolve failed", failure);
        }
    }

    private static boolean prepareModels(MetalDevice device, MetalCommandEncoder commands, Frame frame) {
        if (!GeometryReflectionModelCapture.enabled()) return false;
        // FeatureRenderDispatcher has already captured this frame's poses.
        var models = GeometryReflectionModelCapture.snapshot();
        if (models.worldIdentity() != frame.worldIdentity() || models.sources().isEmpty()
                || !MODEL_RETRY.canAttempt()) return false;
        try {
            if (dynamicModels == null) dynamicModels = new GeometryReflectionDynamicModelGpu(device);
            dynamicModels.prepare(commands, models, frame.originX(), frame.originY(), frame.originZ());
            MODEL_RETRY.succeeded();
            return dynamicModels.matches(models, frame.originX(), frame.originY(), frame.originZ())
                    && dynamicModels.ready();
        } catch (RuntimeException failure) {
            if (dynamicModels != null) {
                dynamicModels.close();
                dynamicModels = null;
            }
            MODEL_RETRY.failed();
            Metallum.LOGGER.warn("WATER_REFLECTION_HIZ retaining scene reflections after model failure ({})",
                    MODEL_RETRY.status(), failure);
            return false;
        }
    }

    private static boolean workspace(MetalDevice device, int sourceWidth, int sourceHeight, int targetWidth, int targetHeight) {
        if (owner == device && sourceWidth == width && sourceHeight == height
                && receiverWidth == targetWidth && receiverHeight == targetHeight
                && !MetalNativeBridge.isNullHandle(workspace)) return true;
        if (owner != null && owner != device) close(owner);
        releaseWorkspace(device);
        owner = device;
        workspace = MetalNativeBridge.metallum_reflection_hiz_create_v2(
                device.metalDeviceHandle(), sourceWidth, sourceHeight, targetWidth, targetHeight);
        if (MetalNativeBridge.isNullHandle(workspace)) {
            fail(device, "workspace creation failed", null);
            return false;
        }
        output = MetalNativeBridge.metallum_reflection_hiz_output_v1(workspace);
        depthPyramid = MetalNativeBridge.metallum_reflection_hiz_pyramid_v1(workspace);
        if (MetalNativeBridge.isNullHandle(output) || MetalNativeBridge.isNullHandle(depthPyramid)) {
            fail(device, "workspace result unavailable", null);
            return false;
        }
        if (arena == null) {
            Arena newArena = Arena.ofConfined();
            try {
                parameters = newArena.allocate(VIEW_BYTES, 16);
            } catch (RuntimeException failure) {
                newArena.close();
                throw failure;
            }
            arena = newArena;
            inverseProjection = new Matrix4f();
            worldFromView = new Matrix4f();
            viewUp = new Vector3f();
        }
        width = sourceWidth;
        height = sourceHeight;
        receiverWidth = targetWidth;
        receiverHeight = targetHeight;
        return true;
    }

    private static MetalGpuTextureView atlas(Minecraft minecraft, Identifier id) {
        try {
            var atlas = minecraft.getAtlasManager().getAtlasOrThrow(id);
            if (atlas.getTextureView() instanceof MetalGpuTextureView view
                    && !view.isClosed() && !view.texture().isClosed()) return view;
        } catch (IllegalArgumentException unavailable) {
            return null;
        }
        return null;
    }

    // ReflectionView.viewUp.w at byte 140. The sign disables the screen pass
    // even while a geometry-only world is still loading its terrain pages.
    static float signedWorldRange(ReflectionTechnology technology, int blocks) {
        if (!technology.usesGeometry()) return 0.0f;
        return technology.usesScreenSpace() ? blocks : -blocks;
    }

    private static void packView(Frame frame, float range) {
        // Sodium rasterizes with the final projection supplied by GameRendererMetalFxMixin.
        // The camera snapshot has neither the Temporal jitter nor the post-projection camera effects.
        Matrix4fc projection = camera.projectionMatrix;
        if ((Object) Minecraft.getInstance().gameRenderer instanceof TerrainProjectionAccess terrain
                && terrain.metallum$terrainRasterProjection() != null) {
            projection = terrain.metallum$terrainRasterProjection();
        }
        projection.invert(inverseProjection);
        putMatrix(0, projection);
        putMatrix(16, inverseProjection);
        camera.viewRotationMatrix.transformDirection(viewUp.set(0.0f, 1.0f, 0.0f)).normalize();
        put4(32, viewUp.x, viewUp.y, viewUp.z, range);
        var fog = camera.fogData;
        put4(36, linear(fog.color.x), linear(fog.color.y), linear(fog.color.z), fog.color.w);
        put4(40, fog.environmentalStart, fog.environmentalEnd, fog.renderDistanceStart, fog.renderDistanceEnd);
        camera.viewRotationMatrix.invert(worldFromView);
        putMatrix(44, worldFromView);
        if (frame != null) {
            put4(60, (float) (camera.pos.x - frame.originX() * 16.0),
                    (float) (camera.pos.y - frame.originY() * 16.0),
                    (float) (camera.pos.z - frame.originZ() * 16.0), GeometryReflectionBvh.HEADER_VECTORS);
        }
    }

    private static float linear(float srgb) {
        if (srgb <= 0.04045f) return Math.max(0.0f, srgb) / 12.92f;
        return (float) Math.pow((srgb + 0.055f) / 1.055f, 2.4);
    }

    private static void putMatrix(int offset, Matrix4fc matrix) {
        put4(offset, matrix.m00(), matrix.m01(), matrix.m02(), matrix.m03());
        put4(offset + 4, matrix.m10(), matrix.m11(), matrix.m12(), matrix.m13());
        put4(offset + 8, matrix.m20(), matrix.m21(), matrix.m22(), matrix.m23());
        put4(offset + 12, matrix.m30(), matrix.m31(), matrix.m32(), matrix.m33());
    }

    private static void put4(int offset, float x, float y, float z, float w) {
        parameters.setAtIndex(ValueLayout.JAVA_FLOAT, offset, x);
        parameters.setAtIndex(ValueLayout.JAVA_FLOAT, offset + 1, y);
        parameters.setAtIndex(ValueLayout.JAVA_FLOAT, offset + 2, z);
        parameters.setAtIndex(ValueLayout.JAVA_FLOAT, offset + 3, w);
    }

    private static void fail(MetalDevice device, String reason, RuntimeException failure) {
        releaseWorkspace(device);
        RETRY.failed();
        Metallum.LOGGER.warn("WATER_REFLECTION_HIZ using analytic water lighting: {} ({})",
                reason, RETRY.status(), failure);
    }

    static void bind(MTLRenderCommandEncoder encoder) {
        if (readyReceiver == null || PlanarReflectionRenderer.isRendering()) return;
        var sampler = (MetalGpuSampler) RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        encoder.setTextureAndSampler(readyReceiver.nativeHandle(), sampler.nativeHandle(),
                AdvancedDirectLightingShaderPatcher.REFLECTION_DEPTH_SLOT, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
        encoder.setTextureAndSampler(output, sampler.nativeHandle(),
                PlanarReflectionLayout.TEXTURE_SLOT, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
    }

    static MemorySegment depthPyramidForCurrentFrame() {
        return readyReceiver == null || PlanarReflectionRenderer.isRendering() || !wantsGlassScene()
                || readyRange < 0.0f
                ? MemorySegment.NULL : depthPyramid;
    }

    private static void releaseWorkspace(MetalDevice device) {
        if (!MetalNativeBridge.isNullHandle(workspace)) device.queueResourceRelease(workspace);
        workspace = MemorySegment.NULL;
        output = MemorySegment.NULL;
        depthPyramid = MemorySegment.NULL;
        readyReceiver = null;
        readyRange = Float.NaN;
    }

    static void close(MetalDevice device) {
        if (owner != device) return;
        releaseWorkspace(device);
        if (arena != null) arena.close();
        if (pageArena != null) pageArena.close();
        if (dynamicModels != null) dynamicModels.close();
        pageArena = null;
        dynamicModels = null;
        arena = null;
        parameters = null;
        owner = null;
        // A failure belongs to the retired device and its workspace, not the next device.
        RETRY.reset();
        MODEL_RETRY.reset();
    }
}
