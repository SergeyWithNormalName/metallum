package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.material.labpbr.LabPbrAtlasRegistry;
import com.metallum.client.metal.render.mtl.MTLRenderCommandEncoder;
import com.metallum.client.renderer.AdaptiveLocalLighting;
import com.metallum.client.renderer.RendererConfig;
import com.metallum.client.compat.sodium.SodiumLightSidecar;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.CompareOp;
import net.minecraft.client.renderer.ShaderManager;
import org.joml.Vector4f;

import java.util.IdentityHashMap;
import java.util.Optional;

/** Optional half-resolution current-submit planar diffuse field for ordinary Sodium SOLID. */
public final class HalfDiffuseRenderer {
    public static final boolean ENABLED = AdaptiveLocalLighting.shadowsRequested();
    public static final String CAPTURE = "METALLUM_HALF_DIFFUSE_CAPTURE_V1";
    private static final String CONSUMER = "METALLUM_HALF_DIFFUSE_CONSUMER_V1";
    private static final String TILE_DIRECT = "METALLUM_TILE_DIRECT_V1";
    private static final int SLOT = 24;
    private static final Vector4f ZERO = new Vector4f();
    private static final GpuFormat COLOR = GpuFormat.RGBA32_FLOAT;
    private static final IdentityHashMap<RenderPipeline, Pipelines> PIPES = new IdentityHashMap<>();

    private enum Receiver { FIELD, SPARSE, TILE_DIRECT }

    private record Pipelines(RenderPipeline capture, RenderPipeline consumer,
                             RenderPipeline sparseMiss, RenderPipeline tileDirect) {}

    // All mutable capture state belongs to the render thread.
    private static MetalDevice owner;
    private static long captureSubmit;
    private static long tileDirectSubmit = Long.MIN_VALUE;
    private static long dynamicListSubmit = Long.MIN_VALUE;
    private static int dynamicNear;
    private static long densitySubmit = Long.MIN_VALUE;
    private static int staticNearby;
    private static RenderTarget target;
    private static boolean capturing;
    private static boolean drawn;
    private static boolean ready;
    private static boolean disabled;

    private HalfDiffuseRenderer() {}

    static boolean needsDynamicList(final long submit) {
        return ENABLED && densitySubmit == submit && staticNearby >= 12;
    }

    static void observeDynamicList(long submit, int count) {
        dynamicListSubmit = submit;
        dynamicNear = count;
    }

    static void observeDensity(long submit, int count) {
        densitySubmit = submit;
        staticNearby = count;
    }

    static void prewarm(MetalDevice device, RenderPipeline pipeline, ShaderManager shaders) {
        if (!ENABLED || SodiumLightSidecar.isConfigured() || LabPbrAtlasRegistry.baseTextureView() == null
                || LabPbrAtlasRegistry.mappedSpriteCount() != 0) {
            return;
        }
        try {
            Pipelines variants = PIPES.get(pipeline);
            if (variants == null) {
                var capture = createCapturePipeline(pipeline);
                var consumer = createConsumerPipeline(pipeline, Receiver.FIELD);
                device.warmSodiumTerrainPipeline(capture, shaders::getShader);
                device.warmSodiumTerrainPipeline(consumer, shaders::getShader);
                RenderPipeline sparse = null;
                RenderPipeline tileDirect = null;
                if (SparseSolidMissCapture.prewarmEvaluator(device)) {
                    try {
                        sparse = createConsumerPipeline(pipeline, Receiver.SPARSE);
                        device.warmSodiumTerrainPipeline(sparse, shaders::getShader);
                        if (SparseSolidMissCapture.TILED) {
                            tileDirect = createConsumerPipeline(pipeline, Receiver.TILE_DIRECT);
                            device.warmSodiumTerrainPipeline(tileDirect, shaders::getShader);
                        }
                    } catch (RuntimeException failure) {
                        SparseSolidMissCapture.failPreflight(failure);
                        sparse = null;
                        tileDirect = null;
                    }
                }
                PIPES.put(pipeline, new Pipelines(capture, consumer, sparse, tileDirect));
            }
        } catch (RuntimeException failure) {
            fail(failure);
        }
    }

    public static void beginFrame() {
        if (!ENABLED) {
            return;
        }
        capturing = false;
        ready = false;
        tileDirectSubmit = Long.MIN_VALUE;
        MetalDevice device = MetalDevice.getInstance();
        if (device == null || owner == device) {
            return;
        }
        if (owner != null) {
            close(owner);
        }
        owner = device;
    }

    public static boolean begin(RenderTarget scene) {
        tileDirectSubmit = Long.MIN_VALUE;
        if (!ENABLED || disabled || capturing || scene == null || owner == null
                || !owner.isAdvancedLightingWorldPassActive() || PlanarReflectionRenderer.isRendering()
                || WaterReducedReflectionRenderer.activeTarget() != null
                || !AdaptiveLocalLighting.eligible(RendererConfig.load())
                || SodiumLightSidecar.isConfigured()
                || owner.isL6TemporalWorldPassActive()
                || PIPES.isEmpty()
                || LabPbrAtlasRegistry.mappedSpriteCount() != 0
                || !owner.matchesAdmittedRenderExtent(scene.width, scene.height)) {
            return false;
        }
        var frame = owner.frameStateTracker().previous();
        if (frame == null || densitySubmit != owner.currentSubmitIndex() || staticNearby < 12) return false;
        int lightCount = frame.advancedLightingWork().lightCount();
        if (lightCount < 64) {
            // No half-resolution capture at this density. Keep full-resolution
            // lighting, evaluating only the receivers left after CUTOUT.
            if (SparseSolidMissCapture.TILED && lightCount > 0) tileDirectSubmit = owner.currentSubmitIndex();
            return false;
        }
        if (dynamicListSubmit != owner.currentSubmitIndex() || dynamicNear > 16) {
            return false;
        }
        captureSubmit = owner.currentSubmitIndex();
        int width = (scene.width + 1) / 2;
        int height = (scene.height + 1) / 2;
        if (width < 2 || height < 2) {
            return false;
        }
        if (target == null || target.width != width || target.height != height) {
            // TextureTarget retirement uses the backend destruction queue.
            RenderTarget previous = target;
            target = owner.createTrackedTextureTarget("Half-res near diffuse", width, height, true, COLOR);
            if (previous != null) {
                previous.destroyBuffers();
            }
        }
        owner.createCommandEncoder().clearColorAndDepthTextures(
                target.getColorTexture(), ZERO, target.getDepthTexture(), 0.0);
        drawn = false;
        capturing = true;
        return true;
    }

    public static void finish(boolean completed) {
        if (!capturing) {
            return;
        }
        capturing = false;
        ready = completed && drawn && !disabled;
        if (ready) {
            owner.createCommandEncoder().prepareTextureForRead((MetalGpuTexture) target.getColorTexture());
        }
    }

    public static void fail(RuntimeException failure) {
        disabled = true;
        ready = false;
        Metallum.LOGGER.warn("Half diffuse capture disabled", failure);
    }

    public static RenderTarget activeTarget() {
        return capturing ? target : null;
    }

    public static boolean capturing() {
        return capturing;
    }

    public static long activeCaptureToken() {
        if (!capturing) {
            return 0L;
        }
        return captureSubmit + 1L;
    }

    public static RenderPipeline pipeline(RenderPipeline ordinary) {
        if (!ENABLED || !isSolid(ordinary) || isCapture(ordinary) || isConsumer(ordinary)) {
            return ordinary;
        }
        boolean direct = SparseSolidMissCapture.active() && tileDirectReady();
        if (!capturing && !direct && !isFieldReady()) {
            return ordinary;
        }
        Pipelines variants = PIPES.get(ordinary);
        if (variants != null) {
            if (direct) return variants.tileDirect() != null ? variants.tileDirect() : ordinary;
            if (!capturing && SparseSolidMissCapture.active() && variants.sparseMiss() != null) return variants.sparseMiss();
            return capturing ? variants.capture() : variants.consumer();
        }
        if (capturing) {
            throw new IllegalStateException("Half diffuse capture pipeline was not preflighted");
        }
        return ordinary;
    }

    static boolean isCapture(RenderPipeline pipeline) {
        return pipeline != null && pipeline.getShaderDefines().flags().contains(CAPTURE);
    }

    static boolean isConsumer(RenderPipeline pipeline) {
        return pipeline.getShaderDefines().flags().contains(CONSUMER);
    }

    static boolean isTileDirect(RenderPipeline pipeline) {
        return pipeline.getShaderDefines().flags().contains(TILE_DIRECT);
    }

    static boolean isSolid(RenderPipeline pipeline) {
        return "pipeline/solid_terrain".equals(pipeline.getLocation().getPath());
    }

    private static boolean canConsume(long submit) {
        return owner != null && !disabled && !capturing && !PlanarReflectionRenderer.isRendering()
                && WaterReducedReflectionRenderer.activeTarget() == null
                && SunShadowRenderer.activeCascadeToken() == 0L
                && submit == owner.currentSubmitIndex();
    }

    private static boolean isFieldReady() {
        return ready && canConsume(captureSubmit);
    }

    private static boolean tileDirectReady() {
        return SparseSolidMissCapture.TILED && canConsume(tileDirectSubmit);
    }

    static boolean canDeferLighting() {
        return isFieldReady() || tileDirectReady();
    }

    static void captureBound(RenderPipeline pipeline) {
        if (capturing && isCapture(pipeline)) {
            drawn = true;
        }
    }

    static void bind(final MTLRenderCommandEncoder encoder, final RenderPipeline pipeline) {
        if (pipeline == null || !isConsumer(pipeline) || isTileDirect(pipeline)) {
            return;
        }
        var texture = (MetalGpuTexture) target.getColorTexture();
        encoder.setTexture(texture.nativeHandle(), SLOT, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
    }

    static void clearPipelines() {
        PIPES.clear();
        ready = false;
        tileDirectSubmit = Long.MIN_VALUE;
        disabled = false;
    }

    static void close(MetalDevice device) {
        if (device != owner) {
            return;
        }
        if (target != null) {
            target.destroyBuffers();
        }
        target = null;
        owner = null;
        capturing = false;
        ready = false;
        tileDirectSubmit = Long.MIN_VALUE;
        disabled = false;
        PIPES.clear();
        dynamicListSubmit = Long.MIN_VALUE;
        densitySubmit = Long.MIN_VALUE;
    }

    private static RenderPipeline createCapturePipeline(RenderPipeline original) {
        return copyPipeline(original)
                .withColorTargetState(new ColorTargetState(Optional.empty(), COLOR, ColorTargetState.WRITE_ALL))
                .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true))
                .withShaderDefine(CAPTURE)
                .build();
    }

    private static RenderPipeline createConsumerPipeline(RenderPipeline original, Receiver receiver) {
        var builder = copyPipeline(original);
        if (original.getColorTargetState() != null) {
            builder.withColorTargetState(original.getColorTargetState());
        }
        if (original.getDepthStencilState() != null) {
            builder.withDepthStencilState(original.getDepthStencilState());
        }
        if (receiver != Receiver.FIELD) builder.withShaderDefine(SparseSolidMissCapture.DEFINE);
        if (receiver == Receiver.TILE_DIRECT) builder.withShaderDefine(TILE_DIRECT);
        return builder.withShaderDefine(CONSUMER).build();
    }

    static RenderPipeline.Builder copyPipeline(RenderPipeline original) {
        var b = RenderPipeline.builder()
                .withLocation(original.getLocation())
                .withVertexShader(original.getVertexShader())
                .withFragmentShader(original.getFragmentShader())
                .withPrimitiveTopology(original.getPrimitiveTopology())
                .withPolygonMode(original.getPolygonMode())
                .withCull(original.isCull());
        var formats = original.getVertexFormatBindings();
        for (int i = 0; i < formats.length; i++) {
            if (formats[i] != null) {
                b.withVertexBinding(i, formats[i]);
            }
        }
        for (var layout : original.getBindGroupLayouts()) {
            b.withBindGroupLayout(layout);
        }
        for (var flag : original.getShaderDefines().flags()) {
            b.withShaderDefine(flag);
        }
        for (var item : original.getShaderDefines().values().entrySet()) {
            b.withShaderDefine(item.getKey(), Float.parseFloat(item.getValue()));
        }
        return b;
    }
}
