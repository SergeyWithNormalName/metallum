package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.lighting.reflection.SsrQuality;
import com.metallum.client.lighting.reflection.WaterReflectionConfig;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionShader;
import com.metallum.client.renderer.PlanarReflectionLayout;
import com.metallum.client.renderer.terrain.TerrainBackendBridge;
import com.metallum.client.lighting.shader.AdvancedDirectLightingShaderPatcher;
import com.metallum.client.metal.render.mtl.MTLRenderCommandEncoder;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.DepthStencilState;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.CompareOp;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.FilterMode;
import org.joml.Vector4f;

import java.util.IdentityHashMap;
import java.util.Optional;

/** Half-resolution raster of the main-view water receivers and their Geometry queries. */
public final class WaterReducedReflectionRenderer {
    private static final boolean OPAQUE_DEPTH = Boolean.getBoolean("metallum.reflection.water.opaqueDepth");
    private static final boolean LEAN_CAPTURE = Boolean.getBoolean("metallum.reflection.water.leanCapture");
    private static final String CAPTURE_DEFINE = "METALLUM_WATER_REDUCED_CAPTURE";
    private static final Vector4f ZERO = new Vector4f();
    private static final Vector4f INVALID = new Vector4f(-1.0f, 0.0f, 0.0f, 0.0f);
    private static final IdentityHashMap<RenderPipeline, RenderPipeline> GEOMETRY_PIPELINES = new IdentityHashMap<>();
    private static final IdentityHashMap<RenderPipeline, RenderPipeline> HIZ_PIPELINES = new IdentityHashMap<>();

    private static MetalDevice owner;
    private static RenderTarget target;
    private static MetalGpuTexture captureOpaqueDepth;
    private static boolean captureOpaqueDepthUsed;
    private static boolean capturing;
    private static boolean captureDrawn;
    private static boolean computeCapture;
    private static boolean previousComputeCapture;
    private static boolean ready;
    private static final ReflectionCaptureRetry RETRY = new ReflectionCaptureRetry();
    private static boolean recreateTarget;
    private static boolean reported;

    private WaterReducedReflectionRenderer() {}

    public static void beginFrame() {
        ready = false;
        if (previousComputeCapture && owner != null && !WaterHiZReflectionRenderer.requested()) close(owner);
    }

    public static boolean wantsOpaqueDepth() {
        return OPAQUE_DEPTH && GeometryReflectionShader.reducedWaterPassEnabled() && GeometryReflectionRuntime.active()
                && MetalDevice.getInstance() != null
                && MetalDevice.getInstance().isAdvancedLightingWorldPassActive();
    }

    public static RenderTarget beginCapture(final RenderTarget scene, final boolean afterOpaque) {
        MetalDevice device = MetalDevice.getInstance();
        if (capturing || scene == null || device == null || !device.isAdvancedLightingWorldPassActive())
            return null;
        boolean compute = WaterHiZReflectionRenderer.requested();
        if (compute ? scene.width < 4 || scene.height < 4 || !WaterHiZReflectionRenderer.canCapture(device, scene.width, scene.height)
                : !GeometryReflectionShader.reducedWaterPassEnabled() || !GeometryReflectionRuntime.active()) {
            return null;
        }
        int width = (scene.width + 1) / 2;
        int height = (scene.height + 1) / 2;
        if (compute) {
            // Use a stable grid across visibility changes. A disabled SSR
            // control must not affect the geometry-only pass.
            SsrQuality grid = GeometryReflectionRuntime.traceTechnology().usesScreenSpace()
                    ? WaterReflectionConfig.getSsrQuality()
                    : SsrQuality.forPreset(com.metallum.client.renderer.RendererConfig.load().lightingPreset());
            height = grid.receiverHeight(scene.width, scene.height);
            width = WaterHiZReflectionRenderer.waterReceiverWidth(scene.width, scene.height, height);
        }
        if (width < 2 || height < 2) return null;
        try {
            if (owner != device) {
                if (owner != null) close(owner);
                owner = device;
            }
            int mode = !compute ? 0 : WaterHiZReflectionRenderer.captureMode();
            RETRY.updateContext(device, scene.width, scene.height, mode);
            if (!RETRY.canAttempt()) return null;
            previousComputeCapture = compute;
            var format = GpuFormat.RGBA32_FLOAT;
            if (recreateTarget || target == null || target.width != width || target.height != height
                    || target.getColorTexture().getFormat() != format) {
                destroyTarget();
                target = device.createTrackedTextureTarget("Water reflection queries", width, height, true, format);
                recreateTarget = false;
            }
            captureOpaqueDepth = null;
            if (!compute && afterOpaque && OPAQUE_DEPTH && (scene.width + 1) / 2 == width && (scene.height + 1) / 2 == height
                    && scene.getDepthTexture() instanceof MetalGpuTexture depth
                    && !depth.isClosed() && depth.getWidth(0) == scene.width && depth.getHeight(0) == scene.height) {
                device.createCommandEncoder().prepareTextureForRead(depth);
                captureOpaqueDepth = depth;
            }
            captureOpaqueDepthUsed = captureOpaqueDepth != null;
            device.createCommandEncoder().clearColorAndDepthTextures(
                    target.getColorTexture(), compute ? ZERO : INVALID, target.getDepthTexture(), 0.0
            );
            captureDrawn = false;
            computeCapture = compute;
            capturing = true;
            return target;
        } catch (RuntimeException failure) {
            fail(failure);
            return null;
        }
    }

    public static boolean capturesWater() {
        return !computeCapture || WaterHiZReflectionRenderer.wantsTranslucentReceivers();
    }

    public static boolean capturesOpaque() {
        return computeCapture && WaterHiZReflectionRenderer.wantsOpaque();
    }

    public static void endCapture(final boolean completed, final RenderTarget scene) {
        capturing = false;
        captureOpaqueDepth = null;
        try {
            TerrainBackendBridge.installed().ifPresent(TerrainBackendBridge::finishReflectionCapture);
        } catch (RuntimeException failure) {
            if (completed) fail(failure);
            return;
        }
        if (completed) RETRY.succeeded();
        if (computeCapture) {
            if (completed && captureDrawn) WaterHiZReflectionRenderer.resolve(owner, scene, target);
            return;
        }
        ready = completed && captureDrawn;
        if (ready && !reported) {
            reported = true;
            Metallum.LOGGER.info("GEOMETRY_WATER_REDUCED_PASS ready extent={}x{}", target.width, target.height);
            if (LEAN_CAPTURE) Metallum.LOGGER.info("Reduced water lean capture active");
            if (captureOpaqueDepthUsed) Metallum.LOGGER.info("Reduced water opaque-depth rejection active");
        }
    }

    public static void fail(final RuntimeException failure) {
        recreateTarget = true;
        captureOpaqueDepth = null;
        ready = false;
        RETRY.failed();
        Metallum.LOGGER.warn("GEOMETRY_WATER_REDUCED_PASS using fallback ({})", RETRY.status(), failure);
    }

    public static RenderTarget activeTarget() {
        return capturing ? target : null;
    }

    public static int computeReceiverFlags() {
        return capturing && computeCapture ? WaterHiZReflectionRenderer.visibleReceiverFlags() : 0;
    }

    public static RenderPipeline pipeline(final RenderPipeline original) {
        if (!capturing || capturePipeline(original)
                || !NativeTerrainRaster.isNativeTerrainPipeline(original)) return original;
        return capturePipeline(original, computeCapture);
    }

    static void prewarmHiZReceiver(final MetalDevice device, final RenderPipeline original) {
        if (NativeTerrainRaster.isNativeTerrainPipeline(original)) {
            device.warmSodiumTerrainPipeline(capturePipeline(original, true), null);
        }
    }

    private static RenderPipeline capturePipeline(final RenderPipeline original, final boolean hiZ) {
        var pipelines = hiZ ? HIZ_PIPELINES : GEOMETRY_PIPELINES;
        return pipelines.computeIfAbsent(original, pipeline -> makeCapturePipeline(pipeline, hiZ));
    }

    static boolean leanCaptureRequested() {
        return LEAN_CAPTURE;
    }

    static boolean capturePipeline(final RenderPipeline pipeline) {
        return isGeometryCapturePipeline(pipeline) || isHiZReceiverPipeline(pipeline);
    }

    static boolean isGeometryCapturePipeline(final RenderPipeline pipeline) {
        return pipeline.getShaderDefines().flags().contains(CAPTURE_DEFINE);
    }

    static boolean isHiZReceiverPipeline(RenderPipeline pipeline) {
        return pipeline.getShaderDefines().flags().contains(WaterHiZReflectionShader.CAPTURE);
    }

    private static RenderPipeline makeCapturePipeline(final RenderPipeline original, final boolean hiZ) {
        var format = GpuFormat.RGBA32_FLOAT;
        var builder = RenderPipeline.builder()
                .withLocation(original.getLocation())
                .withVertexShader(original.getVertexShader())
                .withFragmentShader(original.getFragmentShader())
                .withPrimitiveTopology(original.getPrimitiveTopology())
                .withPolygonMode(original.getPolygonMode())
                .withCull(original.isCull())
                .withColorTargetState(new ColorTargetState(Optional.empty(), format, ColorTargetState.WRITE_ALL))
                .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true));
        var vertexFormats = original.getVertexFormatBindings();
        for (int index = 0; index < vertexFormats.length; index++) {
            if (vertexFormats[index] != null) builder.withVertexBinding(index, vertexFormats[index]);
        }
        for (var layout : original.getBindGroupLayouts()) builder.withBindGroupLayout(layout);
        for (var flag : original.getShaderDefines().flags()) builder.withShaderDefine(flag);
        for (var value : original.getShaderDefines().values().entrySet()) {
            builder.withShaderDefine(value.getKey(), Float.parseFloat(value.getValue()));
        }
        if (hiZ && original.getLocation().getPath().equals("pipeline/translucent_terrain")) {
            builder.withShaderDefine(WaterHiZReflectionShader.WATER);
        }
        return builder.withShaderDefine(hiZ ? WaterHiZReflectionShader.CAPTURE : CAPTURE_DEFINE).build();
    }

    static void capturePipelineBound(final RenderPipeline pipeline) {
        if (capturing && capturePipeline(pipeline)) captureDrawn = true;
    }

    static void bind(final MTLRenderCommandEncoder encoder) {
        if (!GeometryReflectionShader.reducedWaterPassEnabled()) return;
        if (capturing && captureOpaqueDepth != null) {
            var sampler = (MetalGpuSampler) RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            encoder.setTextureAndSampler(
                    captureOpaqueDepth.nativeHandle(), sampler.nativeHandle(),
                    AdvancedDirectLightingShaderPatcher.REFLECTION_DEPTH_SLOT, MetalCompiledRenderPipeline.STAGE_FRAGMENT
            );
        }
        // A half-size query texture must never be decoded as a full-size legacy planar image.
        // Keep binding 11 on the one-pixel invalid sentinel until this full frame is published.
        if (!ready || capturing || !GeometryReflectionRuntime.active()) {
            PlanarReflectionRenderer.bindFallback(encoder);
            return;
        }
        var texture = (MetalGpuTexture) target.getColorTexture();
        var sampler = (MetalGpuSampler) RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        encoder.setTextureAndSampler(
                texture.nativeHandle(), sampler.nativeHandle(), PlanarReflectionLayout.TEXTURE_SLOT,
                MetalCompiledRenderPipeline.STAGE_FRAGMENT
        );
    }

    private static void destroyTarget() {
        RenderTarget old = target;
        target = null;
        if (old != null) old.destroyBuffers();
    }

    static void close(final MetalDevice device) {
        if (owner != device) return;
        destroyTarget();
        GEOMETRY_PIPELINES.clear();
        HIZ_PIPELINES.clear();
        target = null;
        captureOpaqueDepth = null;
        owner = null;
        capturing = false;
        ready = false;
        RETRY.reset();
        recreateTarget = false;
        reported = false;
    }
}
