package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.benchmark.DiagnosticAblationMode;
import com.metallum.client.benchmark.TerrainBatchVolume;
import com.metallum.client.lighting.shader.AdvancedDirectLightingShaderPatcher;
import com.metallum.client.lighting.shader.AdvancedLightingBindingAbi;
import com.metallum.client.lighting.shader.EnvironmentShadowBindingAbi;
import com.metallum.client.lighting.shader.VoxelShadowBindingAbi;
import com.metallum.client.lighting.shader.SparseSolidEraseShaderPatcher;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.bridge.SignedMetalLabNative;
import com.metallum.client.metal.render.mtl.MTLRenderCommandEncoder;
import com.metallum.client.metal.render.mtl.MTLPixelFormat;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.renderer.ShaderManager;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/** Terrain lighting after visibility, with separate compute and tile paths on the render thread. */
public final class SparseSolidMissCapture {
    public static final String DEFINE = "METALLUM_SPARSE_SOLID_LIVE_V1";
    private static final boolean COMPUTE = Boolean.getBoolean("metallum.sparseSolidLive");
    static final boolean JOIN_TERRAIN = !COMPUTE
            && Boolean.parseBoolean(System.getProperty("metallum.joinTerrainPasses", "true"));
    static final boolean TILED = JOIN_TERRAIN
            && Boolean.parseBoolean(System.getProperty("metallum.tileLocalLighting", "true"));
    static final boolean ENABLED = COMPUTE || TILED;
    private static final String[] PLANE_NAMES = {"position", "normal", "albedo", "depth and fog transmittance"};
    private static final int BINDING_COUNT = 10;
    private static MemorySegment evaluator = MemorySegment.NULL;
    private static MetalDevice evaluatorOwner;
    private static SparseSolidMissCapture current;
    private static boolean active;
    private static boolean unavailable;
    private static boolean logged;
    private static boolean loggedMask;
    private static RenderPipeline erasePipeline;

    private final MetalDevice device;
    private final MetalGpuTexture[] textures = new MetalGpuTexture[PLANE_NAMES.length];
    private final Arena arena = Arena.ofConfined();
    private final MemorySegment pairs = arena.allocate(BINDING_COUNT * 16, 8);
    private final MemorySegment context;
    private final int width;
    private final int height;
    private final MTLPixelFormat colorFormat;
    private final int clusterCount;
    private MetalGpuTexture scene;
    private MetalGpuTexture depth;
    private long submit;
    private boolean drawn;
    private boolean joinedCutout;
    private int tilePasses;

    void noteJoinedCutout() {
        joinedCutout = true;
    }

    void resolveTile(MTLRenderCommandEncoder encoder, long submit) {
        if (this.submit != submit) throw new IllegalStateException("Tile lighting submit changed");
        try {
            // Restore the same L3/L4/L6 bindings in case the last draw used
            // a specialized variant. All resources belong to this submit.
            for (int index = 0; index < Tile.SLOTS.length; index++) {
                long at = index * 16L;
                encoder.setBuffer(pairs.get(ADDRESS, at), pairs.get(JAVA_LONG, at + 8),
                        Tile.SLOTS[index], MetalCompiledRenderPipeline.STAGE_FRAGMENT);
            }
            int status = (int) Tile.RESOLVE.invokeExact(context, encoder.handle());
            if (status != 1) throw new IllegalStateException("Tile lighting resolve refused: " + status);
            tilePasses++;
        } catch (Throwable failure) {
            throw nativeFailure("Failed to resolve tile lighting", failure);
        }
    }

    private SparseSolidMissCapture(MetalDevice device, MetalGpuTexture scene, MetalGpuTexture depth, int clusterCount) {
        this.device = device;
        this.width = scene.getWidth(0);
        this.height = scene.getHeight(0);
        this.colorFormat = scene.mtlPixelFormat();
        this.clusterCount = clusterCount;
        if (TILED) {
            try {
                context = (MemorySegment) Tile.TARGETS.invokeExact(evaluator, scene.nativeHandle(), depth.nativeHandle());
                if (context.address() == 0) throw new IllegalStateException("No tile lighting targets");
                return;
            } catch (Throwable failure) {
                arena.close();
                throw nativeFailure("Tile lighting targets unavailable", failure);
            }
        }
        int usage = GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING;
        MemorySegment prepared = MemorySegment.NULL;
        try {
            prepared = Native.prepare(device.metalDeviceHandle(), scene.nativeHandle(),
                    depth.nativeHandle(), evaluator, clusterCount);
            for (int i = 0; i < textures.length; i++) {
                GpuFormat format = i == 3 ? GpuFormat.RG32_FLOAT : GpuFormat.RGBA32_FLOAT;
                textures[i] = (MetalGpuTexture) device.createTexture("Sparse SOLID " + PLANE_NAMES[i],
                        usage, format, width, height, 1, 1);
            }
        } catch (RuntimeException failure) {
            closeTextures();
            if (prepared.address() != 0) Native.destroy(prepared);
            arena.close();
            throw failure;
        }
        this.context = prepared;
    }

    public static boolean begin(RenderTarget target) {
        if (!ENABLED || unavailable || active || erasePipeline == null || SignedMetalLabNative.requested()
                || evaluator.address() == 0 || !HalfDiffuseRenderer.canDeferLighting() || target == null
                || DiagnosticAblationMode.getSystemCurrent() != DiagnosticAblationMode.FULL_ADVANCED
                || Boolean.getBoolean("metallum.shadow.debug.visualize")) return false;
        var device = MetalDevice.getInstance();
        if (device == null || !(target.getColorTexture() instanceof MetalGpuTexture color)
                || !(target.getDepthTexture() instanceof MetalGpuTexture depth)
                || depth.getFormat() != GpuFormat.D32_FLOAT
                || color.getFormat() != GpuFormat.RGBA16_FLOAT || device != evaluatorOwner) return false;
        if (TILED && (device.terrainAuthoredLabPbr() || !device.acceptsTileLightingTargets(color, depth))) return false;
        int clusterCount = device.sparseMissClusterCount();
        if (clusterCount <= 0) return false;
        long submit = device.currentSubmitIndex();
        try {
            if (current == null || !current.matches(device, color, clusterCount)) {
                var previous = current;
                current = new SparseSolidMissCapture(device, color, depth, clusterCount);
                if (previous != null) previous.close();
            }
            if (!device.fillSparseMissInputs(current.pairs, submit)) return false;
            current.scene = color;
            current.depth = depth;
            current.submit = submit;
            current.drawn = false;
            current.joinedCutout = false;
            current.tilePasses = 0;
            active = true;
            return true;
        } catch (RuntimeException | LinkageError failure) {
            unavailable = true;
            Metallum.LOGGER.error("SPARSE_SOLID_LIVE_PREPARE_REFUSED", failure);
            return false;
        }
    }

    private boolean matches(MetalDevice device, MetalGpuTexture color, int clusterCount) {
        return this.device == device && width == color.getWidth(0) && height == color.getHeight(0)
                && colorFormat == color.mtlPixelFormat() && this.clusterCount == clusterCount;
    }

    public static void finish(boolean rendered) {
        if (!active) return;
        active = false;
        var renderer = current;
        try {
            if (!rendered || !renderer.drawn) return;
            renderer.device.createCommandEncoder().encodeSparseSolidMiss(renderer);
            if (!logged) {
                logged = true;
                if (TILED) {
                    Metallum.LOGGER.info("TILE_LOCAL_LIGHTING submit={} extent={}x{} encoders={} joined_cutout={}",
                            renderer.submit, renderer.width, renderer.height, renderer.tilePasses, renderer.joinedCutout);
                } else {
                    Metallum.LOGGER.info("SPARSE_SOLID_LIVE_COMPOSITE submit={} width={} height={} clusters={}",
                            renderer.submit, renderer.width, renderer.height, renderer.clusterCount);
                }
            }
        } finally {
            renderer.scene = null;
            renderer.depth = null;
        }
    }

    static boolean prewarmEvaluator(MetalDevice device) {
        if (!ENABLED || unavailable || SignedMetalLabNative.requested()) return false;
        if (evaluatorOwner == device && evaluator.address() != 0) return true;
        try (Arena temporary = Arena.ofConfined()) {
            if (TILED) {
                if (!NativeTerrainRaster.supportsCompleteRaster()) return false;
                evaluator = (MemorySegment) Tile.PIPELINES.invokeExact(device.metalDeviceHandle());
                if (evaluator.address() == 0) throw new IllegalStateException("Tile lighting PSOs unavailable");
                evaluatorOwner = device;
                return true;
            }
            boolean nativeTerrain = NativeTerrainRaster.usesSparseEvaluator();
            MemorySegment source = MemorySegment.NULL;
            if (!nativeTerrain) {
                String msl = MetalCrossShaderCompiler.compileSparseSolidCompute(
                        AdvancedDirectLightingShaderPatcher.sparseSolidComputeSource());
                source = temporary.allocateFrom(msl);
            }
            evaluator = (MemorySegment) Native.EVALUATOR.invokeExact(device.metalDeviceHandle(), source);
            if (evaluator.address() == 0) throw new IllegalStateException("Sparse SOLID evaluator rejected");
            evaluatorOwner = device;
            Metallum.LOGGER.info("SPARSE_SOLID_LIVE_EVALUATOR backend={}", nativeTerrain ? "native_msl" : "glsl");
            return true;
        } catch (Throwable failure) {
            failPreflight(failure);
            return false;
        }
    }

    static void failPreflight(Throwable failure) {
        if (failure instanceof VirtualMachineError fatal) throw fatal;
        unavailable = true;
        Metallum.LOGGER.warn("Sparse SOLID disabled during preflight", failure);
    }

    static void prewarmErase(MetalDevice device, RenderPipeline pipeline, ShaderManager shaders) {
        if (!prewarmEvaluator(device)) return;
        try {
            var variant = HalfDiffuseRenderer.copyPipeline(pipeline);
            if (pipeline.getColorTargetState() != null) variant.withColorTargetState(pipeline.getColorTargetState());
            if (pipeline.getDepthStencilState() != null) variant.withDepthStencilState(pipeline.getDepthStencilState());
            var erase = variant.withShaderDefine(SparseSolidEraseShaderPatcher.DEFINE).build();
            device.warmSodiumTerrainPipeline(erase, shaders::getShader);
            erasePipeline = erase;
        } catch (RuntimeException failure) {
            failPreflight(failure);
        }
    }

    public static RenderPipeline pipeline(RenderPipeline pipeline) {
        if (!active() || !current.drawn
                || !"pipeline/cutout_terrain".equals(pipeline.getLocation().getPath())) return pipeline;
        return erasePipeline;
    }

    static void release(MetalDevice device) {
        if (current != null && current.device == device) {
            active = false;
            current.close();
            current = null;
        }
        if (evaluatorOwner == device) {
            MetalNativeBridge.metallum_release_object(evaluator);
            evaluator = MemorySegment.NULL;
            evaluatorOwner = null;
        }
        erasePipeline = null;
        unavailable = false;
    }

    static boolean active() { return active; }

    static boolean requested(RenderPipeline pipeline) {
        return pipeline != null && (pipeline.getShaderDefines().flags().contains(DEFINE) || erase(pipeline));
    }

    static boolean erase(RenderPipeline pipeline) {
        return pipeline != null && pipeline.getShaderDefines().flags().contains(SparseSolidEraseShaderPatcher.DEFINE);
    }

    static SparseSolidMissCapture attachments(RenderPipeline pipeline, MetalGpuTexture color) {
        return active() && current.scene == color && requested(pipeline) ? current : null;
    }

    static void setFormats(MemorySegment descriptor, boolean erase) {
        if (!ENABLED || descriptor.address() == 0) throw new IllegalStateException("Missing sparse SOLID descriptor");
        try {
            int status = TILED ? (int) Tile.FORMATS.invokeExact(descriptor)
                    : (int) Attachments.FORMATS.invokeExact(descriptor, erase ? 1 : 0);
            if (status != 1)
                throw new IllegalStateException("MRT format rejected");
        } catch (Throwable failure) {
            throw nativeFailure("Failed to set sparse SOLID formats", failure);
        }
    }

    MTLRenderCommandEncoder encoder(MemorySegment commands, MemorySegment color, MemorySegment auxiliary,
            MemorySegment depthHandle, int width, int height, int colorLoad, float red, float green, float blue, float alpha,
            boolean clearAuxiliary, boolean clearDepth, double depthValue, boolean erase, int timingStage) {
        try {
            MemorySegment handle = TILED
                    ? (MemorySegment) Tile.BEGIN.invokeExact(context, commands, color, auxiliary, depthHandle,
                            colorLoad, red, green, blue, alpha, clearAuxiliary ? 1 : 0, clearDepth ? 1 : 0,
                            depthValue, timingStage)
                    : (MemorySegment) Attachments.ENCODER.invokeExact(commands, color, auxiliary, depthHandle,
                            textures[0].nativeHandle(), textures[1].nativeHandle(), textures[2].nativeHandle(),
                            textures[3].nativeHandle(),
                            (double) width, (double) height, colorLoad, red, green, blue, alpha,
                            clearAuxiliary ? 1 : 0, clearDepth ? 1 : 0, depthValue, drawn ? 0 : 1, erase ? 1 : 0);
            if (handle.address() == 0) throw new IllegalStateException("Sparse SOLID encoder rejected attachments");
            if (!erase) drawn = true;
            if (!TILED && erase && !loggedMask) {
                loggedMask = true;
                Metallum.LOGGER.info("SPARSE_SOLID_LIVE_CUTOUT_MASK submit={}", this.submit);
            }
            return MTLRenderCommandEncoder.sparseMiss(handle);
        } catch (Throwable failure) {
            throw nativeFailure("Failed to open sparse SOLID targets", failure);
        }
    }

    void encode(MemorySegment commands, MemorySegment fence, long submit) {
        if (this.submit != submit) throw new IllegalStateException("Sparse SOLID submit changed");
        if (TILED) {
            if (tilePasses == 0) throw new IllegalStateException("Missing terrain tile resolve");
            TerrainBatchVolume.recordTileLighting(tilePasses, joinedCutout);
            return;
        }
        try {
            int status = (int) Native.ENCODE.invokeExact(context, commands, fence, scene.nativeHandle(),
                    depth.nativeHandle(), textures[0].nativeHandle(), textures[1].nativeHandle(),
                    textures[2].nativeHandle(), textures[3].nativeHandle(), pairs, clusterCount);
            if (status != 1) throw new IllegalStateException("Native sparse SOLID repair refused: " + status);
        } catch (Throwable failure) {
            throw nativeFailure("Failed to repair sparse SOLID lighting", failure);
        }
    }

    static void pair(MemorySegment pairs, int index, MemorySegment handle, long offset) {
        long location = index * 16L;
        pairs.set(ADDRESS, location, handle);
        pairs.set(JAVA_LONG, location + 8, offset);
    }

    private void close() {
        closeTextures();
        arena.close();
        device.createCommandEncoder().queueForDestroy(() -> {
            if (TILED) MetalNativeBridge.metallum_release_object(context);
            else Native.destroy(context);
        });
    }

    private void closeTextures() {
        for (var texture : textures) if (texture != null) texture.close();
    }

    private static IllegalStateException nativeFailure(String message, Throwable failure) {
        if (failure instanceof VirtualMachineError fatal) throw fatal;
        return new IllegalStateException(message, failure);
    }

    private static MethodHandle bind(String symbol, FunctionDescriptor descriptor) {
        return MetalNativeBridge.bindSparseSolidSymbol("metallum_sparse_solid_" + symbol, descriptor);
    }

    private static final class Tile {
        // In the order written by MetalDevice.fillSparseMissInputs.
        static final int[] SLOTS = {
                AdvancedLightingBindingAbi.WORLD_LIGHTS_SLOT, VoxelShadowBindingAbi.SHADOW_REF_BUFFER_SLOT,
                VoxelShadowBindingAbi.VISIBILITY_CACHE_BUFFER_SLOT, VoxelShadowBindingAbi.PROXY_BUFFER_SLOT,
                VoxelShadowBindingAbi.PARAMS_BUFFER_SLOT, EnvironmentShadowBindingAbi.PARAMS_SLOT,
                AdvancedLightingBindingAbi.PARAMS_SLOT, AdvancedLightingBindingAbi.LIGHTS_SLOT,
                AdvancedLightingBindingAbi.CLUSTER_HEADERS_SLOT, AdvancedLightingBindingAbi.CLUSTER_INDICES_SLOT
        };
        static final MethodHandle PIPELINES = bind("tile_pipelines", FunctionDescriptor.of(ADDRESS, ADDRESS));
        static final MethodHandle TARGETS = bind("tile_targets", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, ADDRESS));
        static final MethodHandle FORMATS = bind("tile_formats", FunctionDescriptor.of(JAVA_INT, ADDRESS));
        static final MethodHandle BEGIN = bind("tile_begin", FunctionDescriptor.of(ADDRESS,
                ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT, JAVA_FLOAT, JAVA_FLOAT,
                JAVA_FLOAT, JAVA_FLOAT, JAVA_INT, JAVA_INT, JAVA_DOUBLE, JAVA_INT));
        static final MethodHandle RESOLVE = bind("tile_resolve", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
    }

    private static final class Attachments {
        static final MethodHandle FORMATS = bind("formats", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));
        static final MethodHandle ENCODER = bind("encoder", FunctionDescriptor.of(ADDRESS,
                ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS,
                JAVA_DOUBLE, JAVA_DOUBLE, JAVA_INT, JAVA_FLOAT, JAVA_FLOAT, JAVA_FLOAT, JAVA_FLOAT,
                JAVA_INT, JAVA_INT, JAVA_DOUBLE, JAVA_INT, JAVA_INT));
    }

    private static final class Native {
        static final MethodHandle EVALUATOR = bind("evaluator", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));
        static final MethodHandle PREPARE = bind("prepare",
                FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT));
        static final MethodHandle DESTROY = bind("destroy", FunctionDescriptor.ofVoid(ADDRESS));
        static final MethodHandle ENCODE = bind("encode", FunctionDescriptor.of(JAVA_INT,
                ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT));

        static MemorySegment prepare(MemorySegment device, MemorySegment color, MemorySegment depth,
                                     MemorySegment evaluator, int clusterCount) {
            try {
                MemorySegment prepared = (MemorySegment) PREPARE.invokeExact(device, color, depth, evaluator, clusterCount);
                if (prepared.address() == 0) throw new IllegalStateException("Native sparse SOLID preparation rejected");
                return prepared;
            } catch (Throwable failure) {
                throw nativeFailure("Failed to prepare sparse SOLID lighting", failure);
            }
        }

        static void destroy(MemorySegment context) {
            try {
                DESTROY.invokeExact(context);
            } catch (Throwable failure) {
                throw nativeFailure("Failed to destroy sparse SOLID lighting", failure);
            }
        }
    }
}
