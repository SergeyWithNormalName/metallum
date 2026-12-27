package com.metallum.client.metal.render;

import com.metallum.client.lighting.cloud.CloudAppearanceShader;
import com.metallum.client.gi.live.GiLiveRuntime;
import com.metallum.client.gi.receiver.GiReceiverRuntime;
import com.metallum.client.hdr.DistantHorizonsShaders;
import com.metallum.client.hdr.HdrPipelinePolicy;
import com.metallum.client.hdr.HdrShaderFlavor;
import com.metallum.client.hdr.MetallumMaterialPreflightGate;
import com.metallum.client.hdr.SceneLinearPreflightGate;
import com.metallum.client.lighting.reflection.VertexReflectionExperiment;
import com.metallum.client.lighting.shader.AdvancedLightingPreflightGate;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.mtl.*;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.BlendFunction;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.platform.PolygonMode;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.blaze3d.vulkan.glsl.ShaderCompileException;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import com.metallum.client.lighting.shader.GlassOpticsShader;

import java.lang.foreign.MemorySegment;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Environment(EnvType.CLIENT)
final class MetalCompiledRenderPipeline implements CompiledRenderPipeline, AutoCloseable {
    enum ResourceKind {
        UNIFORM_BUFFER,
        SAMPLED_IMAGE,
        TEXEL_BUFFER
    }

    static final int STAGE_VERTEX = 1;
    static final int STAGE_FRAGMENT = 2;
    static final int STAGE_ALL = STAGE_VERTEX | STAGE_FRAGMENT;

    static boolean usesStraightAlphaBlend(final RenderPipeline pipeline) {
        ColorTargetState target = pipeline.getColorTargetState();
        return target != null && target.blendFunction().filter(BlendFunction.TRANSLUCENT::equals).isPresent();
    }

    record ResourceBinding(ResourceKind kind, String name, int bindingIndex, int stageMask,
                           @Nullable GpuFormat texelBufferFormat) {
    }

    record ShaderVariantSource(
            String vertexMsl,
            String fragmentMsl,
            String vertexEntryPoint,
            String fragmentEntryPoint,
            List<ResourceBinding> resources,
            boolean semanticOutput,
            SignedMetalLabWriterKind signedMetalLabWriterKind,
            NativeTerrainRaster.@Nullable Specialization terrainSpecialization
    ) {
        ShaderVariantSource(String vertexMsl, String fragmentMsl, String vertexEntryPoint, String fragmentEntryPoint,
                            List<ResourceBinding> resources, boolean semanticOutput, SignedMetalLabWriterKind writerKind) {
            this(vertexMsl, fragmentMsl, vertexEntryPoint, fragmentEntryPoint, resources, semanticOutput, writerKind, null);
        }

        ShaderVariantSource(String vertexMsl, String fragmentMsl, String vertexEntryPoint, String fragmentEntryPoint,
                            List<ResourceBinding> resources, boolean semanticOutput) {
            this(vertexMsl, fragmentMsl, vertexEntryPoint, fragmentEntryPoint, resources, semanticOutput,
                    SignedMetalLabWriterKind.NONE);
        }
    }

    @FunctionalInterface
    interface DeferredShader {
        ShaderVariantSource compile() throws ShaderCompileException;
    }

    private record ShaderFunctions(
            MemorySegment vertex,
            MemorySegment fragment,
            boolean semanticOutput,
            GlassOpticsShader.BlendMode glassBlend,
            NativeTerrainRaster.@Nullable Specialization terrainSpecialization
    ) {
        ShaderFunctions(MemorySegment vertex, MemorySegment fragment,
                        boolean semanticOutput, GlassOpticsShader.BlendMode glassBlend) {
            this(vertex, fragment, semanticOutput, glassBlend, null);
        }

        boolean isValid() {
            return !MetalNativeBridge.isNullHandle(this.vertex)
                    && !MetalNativeBridge.isNullHandle(this.fragment);
        }
    }

    private final List<ResourceBinding> resources;
    private final Map<String, ResourceBinding> resourcesByName;
    private final ResourceBinding[] resourcesByBindingIndex;
    private final long allResourceMask;
    private final int firstAvailableVertexBufferSlot;
    private final boolean usesSodiumLightSidecar;
    private final boolean nativeAdvancedTerrainCoverage;
    private final int sodiumLightSidecarBufferSlot;
    private final MTLCullMode cullMode;
    private final MTLTriangleFillMode fillMode;
    private final float depthBiasScaleFactor;
    private final float depthBiasConstant;
    private final MTLPrimitiveType topology;
    private final int vertexBufferCount;
    private final HdrPipelinePolicy.Role hdrRole;
    final int lodLightingSlot;
    final boolean lodComposite;
    final boolean lodFogApply;
    final boolean lodWater;
    final boolean lodCloudDepth;
    private final boolean declaresSceneColor;
    private final boolean stylesVisibleClouds;
    private final boolean steppedCloudMesh;
    private final Map<HdrShaderFlavor, ShaderFunctions> shaderFunctions;
    private final Map<HdrShaderFlavor, DeferredShader> deferredShaders = new EnumMap<>(HdrShaderFlavor.class);
    private final Map<HdrShaderFlavor, ShaderFunctions> signedMetalLabFunctions = new java.util.EnumMap<>(HdrShaderFlavor.class);
    private final Map<HdrShaderFlavor, SignedMetalLabWriterKind> signedMetalLabWriterKinds = new java.util.EnumMap<>(HdrShaderFlavor.class);
    private SignedMetalLabRasterParams.EmittedClipMapping signedMetalLabProducerMapping;

    private static final java.util.concurrent.atomic.AtomicInteger compilationCounter = new java.util.concurrent.atomic.AtomicInteger(0);
    private static final Set<String> UNKNOWN_FP16_PIPELINES_LOGGED = ConcurrentHashMap.newKeySet();
    private static final Identifier MOJANG_LOGO_PIPELINE = Identifier.withDefaultNamespace("pipeline/mojang_logo");

    private final MemorySegment depthStencilState;
    private final MetalDevice device;
    private final RenderPipeline info;
    private final boolean isValid;
    private boolean closed = false;
    private long legacyColorFormatsLogged;
    private long legacyHdrSemanticColorFormatsLogged;
    private long sceneRasterColorFormatsLogged;
    private long scenePostColorFormatsLogged;
    private long materialColorFormatsLogged;
    private long advancedMaterialColorFormatsLogged;
    private long zeroSkyMaterialColorFormatsLogged;
    private boolean waterOnlyDrawLogged;
    private long temporalL6MaterialColorFormatsLogged;
    private long advancedAmbientMaterialColorFormatsLogged;
    private long reactiveMaterialColorFormatsLogged;
    private long reactiveAmbientMaterialColorFormatsLogged;
    private long sunShadowColorFormatsLogged;

    private final Map<PipelineKey, OwnedPipelineHandle> pipelines = new HashMap<>();

    private record PipelineKey(
            HdrShaderFlavor flavor,
            MTLPixelFormat colorFormat,
            MTLPixelFormat depthFormat,
            MTLPixelFormat stencilFormat,
            MTLPixelFormat signedDeltaFormat,
            MTLPixelFormat metalGuideFormat,
            boolean waterOnly
    ) {
        PipelineKey(HdrShaderFlavor flavor, MTLPixelFormat color, MTLPixelFormat depth, MTLPixelFormat stencil) {
            this(flavor, color, depth, stencil, MTLPixelFormat.Invalid, MTLPixelFormat.Invalid);
        }

        PipelineKey(HdrShaderFlavor flavor, MTLPixelFormat color, MTLPixelFormat depth, MTLPixelFormat stencil,
                    MTLPixelFormat signedDeltaFormat, MTLPixelFormat metalGuideFormat) {
            this(flavor, color, depth, stencil, signedDeltaFormat, metalGuideFormat, false);
        }

        static PipelineKey forWater(HdrShaderFlavor flavor, MTLPixelFormat color, MTLPixelFormat depth, MTLPixelFormat stencil) {
            return new PipelineKey(flavor, color, depth, stencil,
                    MTLPixelFormat.Invalid, MTLPixelFormat.Invalid, true);
        }

        boolean signedMetalLab() {
            return signedDeltaFormat == MTLPixelFormat.RGBA16Float && metalGuideFormat == MTLPixelFormat.R16Uint;
        }
    }

    MetalCompiledRenderPipeline(
            final MetalDevice device,
            final RenderPipeline info,
            final HdrPipelinePolicy.Role hdrRole,
            final Map<HdrShaderFlavor, ShaderVariantSource> variants
    ) {
        this(device, info, hdrRole, variants, Map.of());
    }

    MetalCompiledRenderPipeline(
            final MetalDevice device,
            final RenderPipeline info,
            final HdrPipelinePolicy.Role hdrRole,
            final Map<HdrShaderFlavor, ShaderVariantSource> variants,
            final Map<HdrShaderFlavor, DeferredShader> deferredShaders
    ) {
        this.device = device;
        this.info = info;
        this.hdrRole = hdrRole;
        // DH also copies between its own encoded scratch textures. Never
        // promote those attachments to scene color just because of a blit.
        this.declaresSceneColor = hdrRole.supportsSceneLinearFlavor()
                && !DistantHorizonsShaders.isCopy(
                        info.getLocation().getNamespace(), info.getLocation().getPath());
        ShaderVariantSource material = variants.get(HdrShaderFlavor.METALLUM);
        this.stylesVisibleClouds = material != null
                && material.vertexMsl().contains("MetallumCloudSkyAppearance");
        this.steppedCloudMesh = this.stylesVisibleClouds
                && material.fragmentMsl().contains(CloudAppearanceShader.EDGE_VARYING);

        this.lodCloudDepth = this.steppedCloudMesh && DistantCloudDepth.patched(material.fragmentMsl());
        this.deferredShaders.putAll(deferredShaders);
        ShaderVariantSource legacy = variants.get(HdrShaderFlavor.LEGACY);
        boolean halfDiffuseConsumer = HalfDiffuseRenderer.isConsumer(info);
        boolean utilityReceiver = WaterReducedReflectionRenderer.isHiZReceiverPipeline(info) || HalfDiffuseRenderer.isCapture(info);
        ShaderVariantSource canonical = legacy;
        if (canonical == null) {
            canonical = variants.get(HdrShaderFlavor.METALLUM_ADVANCED);
            if (canonical == null || canonical.terrainSpecialization() == null
                    || !(utilityReceiver || halfDiffuseConsumer || deferredShaders.containsKey(HdrShaderFlavor.LEGACY))) {
                throw new IllegalArgumentException("Pipeline is missing its canonical shader flavor: " + info.getLocation());
            }
        }
        boolean nativeWarmup = legacy == null;
        if (halfDiffuseConsumer && (!hdrRole.supportsSceneLinearFlavor()
                || !variants.containsKey(HdrShaderFlavor.METALLUM_ADVANCED)
                || !variants.containsKey(HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE))) {
            throw new IllegalArgumentException("Half diffuse terrain requires Basic and Reactive Advanced shaders");
        }
        if (!halfDiffuseConsumer && SceneLinearPreflightGate.shouldCompileSceneVariants()
                && hdrRole.supportsSceneLinearFlavor()
                && !variants.containsKey(hdrRole.sceneLinearFlavor())
                && !deferredShaders.containsKey(hdrRole.sceneLinearFlavor())) {
            throw new IllegalArgumentException("Pipeline is missing its scene-linear shader flavor: " + info.getLocation());
        }
        if (!halfDiffuseConsumer && MetallumMaterialPreflightGate.shouldCompileMaterialVariants()
                && hdrRole.supportsSceneLinearFlavor()
                && !variants.containsKey(HdrShaderFlavor.METALLUM)
                && !deferredShaders.containsKey(HdrShaderFlavor.METALLUM)) {
            throw new IllegalArgumentException("Pipeline is missing its METALLUM material flavor: " + info.getLocation());
        }

        this.resources = canonical.resources();
        this.resourcesByName = this.resources.stream().collect(
                java.util.stream.Collectors.toUnmodifiableMap(ResourceBinding::name, binding -> binding)
        );

        long resourceMask = 0L;
        for (ResourceBinding binding : this.resources) {
            if (binding.bindingIndex() < 0 || binding.bindingIndex() >= Long.SIZE) {
                throw new IllegalStateException("Pipeline " + info.getLocation() + " has binding index "
                        + binding.bindingIndex() + ", limit is " + (Long.SIZE - 1));
            }
            resourceMask |= 1L << binding.bindingIndex();
        }
        this.resourcesByBindingIndex = new ResourceBinding[Long.SIZE];
        for (ResourceBinding binding : this.resources) {
            if (this.resourcesByBindingIndex[binding.bindingIndex()] != null) {
                throw new IllegalStateException("Pipeline " + info.getLocation()
                        + " repeats binding index " + binding.bindingIndex());
            }
            this.resourcesByBindingIndex[binding.bindingIndex()] = binding;
        }
        this.allResourceMask = resourceMask;

        this.firstAvailableVertexBufferSlot = firstAvailableVertexBufferSlot(this.resources);
        this.lodComposite = "distanthorizons".equals(info.getLocation().getNamespace())
                && "mc_composite_reverse_z".equals(info.getLocation().getPath())
                && canonical.fragmentMsl().contains("compositeFragUniformBlock")
                && canonical.fragmentMsl().contains("uDhDepthTexture");
        this.lodFogApply = "distanthorizons".equals(info.getLocation().getNamespace())
                && "fog_apply_to_dh".equals(info.getLocation().getPath())
                && canonical.fragmentMsl().contains("uSourceColorTexture");
        this.lodWater = "distanthorizons".equals(info.getLocation().getNamespace())
                && variants.values().stream().anyMatch(v -> DistantWaterShader.patched(v.fragmentMsl()));
        this.lodLightingSlot = "distanthorizons".equals(info.getLocation().getNamespace())
                && DistantHorizonsLighting.isPatched(canonical.vertexMsl())
                ? DistantHorizonsLighting.SLOT : -1;
        this.usesSodiumLightSidecar = SodiumLightSidecarMslPatcher.isPatched(canonical.vertexMsl());
        this.sodiumLightSidecarBufferSlot = this.usesSodiumLightSidecar
                ? Math.addExact(this.firstAvailableVertexBufferSlot, MetalRenderPass.MAX_VERTEX_BUFFERS)
                : -1;
        validateSodiumLightSidecarVariants(info, variants, this.usesSodiumLightSidecar,
                this.sodiumLightSidecarBufferSlot);
        this.cullMode = info.isCull() ? MTLCullMode.Back : MTLCullMode.None;
        this.fillMode = info.getPolygonMode() == PolygonMode.WIREFRAME ? MTLTriangleFillMode.Lines : MTLTriangleFillMode.Fill;
        this.topology = MTLPrimitiveType.from(info.getPrimitiveTopology());
        this.vertexBufferCount = info.getVertexFormatBindings().length;
        boolean measureNativeWarmup = nativeWarmup && SodiumNativePreflight.isActive();
        long functionStart = measureNativeWarmup ? System.nanoTime() : 0L;
        Map<HdrShaderFlavor, ShaderFunctions> compiledFunctions = new java.util.EnumMap<>(HdrShaderFlavor.class);
        device.warmShaderLibraries(variants.values());
        boolean allFunctionsValid = true;
        boolean sidecarSceneVariantsValid = true;
        for (Map.Entry<HdrShaderFlavor, ShaderVariantSource> entry : variants.entrySet()) {
            ShaderVariantSource variant = entry.getValue();
            ShaderFunctions functions = createShaderFunctions(variant);
            if (entry.getKey() != HdrShaderFlavor.LEGACY && !functions.isValid()) {
                if (WaterReducedReflectionRenderer.isHiZReceiverPipeline(info) || HalfDiffuseRenderer.isCapture(info) || HalfDiffuseRenderer.isConsumer(info)) {
                    throw new IllegalStateException("Metal rejected water Hi-Z receiver functions");
                }
                if (entry.getKey() == HdrShaderFlavor.METALLUM) {
                    MetallumMaterialPreflightGate.rejectMaterialVariant(
                            "Metal rejected METALLUM functions for " + info.getLocation()
                    );
                } else if (entry.getKey() == HdrShaderFlavor.METALLUM_ADVANCED
                        || entry.getKey() == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE) {
                    if (nativeWarmup) allFunctionsValid = false;
                    AdvancedLightingPreflightGate.rejectAdvancedVariant(
                            "Metal rejected " + entry.getKey() + " functions for " + info.getLocation()
                    );
                } else if (entry.getKey() == HdrShaderFlavor.SUN_SHADOW) {
                    AdvancedLightingPreflightGate.rejectAdvancedVariant(
                            "Metal rejected L4 shadow functions for " + info.getLocation()
                    );
                } else if (entry.getKey() == HdrShaderFlavor.LEGACY_HDR_SEMANTIC) {
                    com.metallum.Metallum.LOGGER.warn(
                            "Metal rejected Legacy HDR semantic functions for {}; output remains on the base Legacy shader",
                            info.getLocation()
                    );
                } else if (this.usesSodiumLightSidecar) {
                    sidecarSceneVariantsValid = false;
                } else {
                    SceneLinearPreflightGate.rejectSceneVariant(
                            "Metal rejected " + entry.getKey() + " functions for " + info.getLocation()
                    );
                }
                continue;
            }
            compiledFunctions.put(entry.getKey(), functions);
            allFunctionsValid &= functions.isValid();
        }
        this.shaderFunctions = compiledFunctions;
        this.nativeAdvancedTerrainCoverage = nativeWarmup && deferredShaders.containsKey(HdrShaderFlavor.LEGACY)
                && compiledFunctions.containsKey(HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY)
                && compiledFunctions.containsKey(HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY);
        long pipelineStart = measureNativeWarmup ? System.nanoTime() : 0L;

        MTLCompareFunction depthCompareOp;
        int depthWrite;
        var depthStencilState = info.getDepthStencilState();
        if (depthStencilState == null) {
            depthCompareOp = MTLCompareFunction.Always;
            depthWrite = 0;
            this.depthBiasScaleFactor = 0.0f;
            this.depthBiasConstant = 0.0f;
        } else {
            depthCompareOp = MTLCompareFunction.from(depthStencilState.depthTest());
            depthWrite = depthStencilState.writeDepth() ? 1 : 0;
            this.depthBiasScaleFactor = depthStencilState.depthBiasScaleFactor();
            this.depthBiasConstant = depthStencilState.depthBiasConstant();
        }

        this.depthStencilState = MetalNativeBridge.MTLDevice_makeDepthStencilState(
                device.metalDeviceHandle(),
                depthCompareOp,
                depthWrite
        );

        var colorTarget = info.getColorTargetState();
        MTLPixelFormat colorFormat = colorTarget != null ? MTLPixelFormat.from(colorTarget.format()) : MTLPixelFormat.RGBA8Unorm;
        if (nativeWarmup && !utilityReceiver && com.metallum.client.hdr.MetallumMaterialState.requiresFp16Scene()) {
            colorFormat = MTLPixelFormat.RGBA16Float;
        }
        HdrShaderFlavor initialFlavor = nativeWarmup ? HdrShaderFlavor.METALLUM_ADVANCED : selectFlavor(colorFormat, false);
        ShaderFunctions initialFunctions = this.shaderFunctions.get(initialFlavor);

        MemorySegment withoutDepth = MemorySegment.NULL;
        MemorySegment withDepth = MemorySegment.NULL;
        boolean sidecarScenePipelinesValid = true;
        boolean nativeAdvancedPipelinesValid = true;
        if (allFunctionsValid && initialFunctions != null && initialFunctions.isValid()) {
            try (MTLVertexDescriptor vertexDescriptor = buildVertexDescriptor(info, this.firstAvailableVertexBufferSlot)) {
                if (!nativeWarmup) {
                    withoutDepth = compileAndCache(
                            new PipelineKey(
                                    initialFlavor,
                                    colorFormat,
                                    MTLPixelFormat.Invalid,
                                    MTLPixelFormat.Invalid
                            ),
                            initialFunctions,
                            vertexDescriptor
                    );
                }
                withDepth = compileAndCache(
                        new PipelineKey(
                                initialFlavor,
                                colorFormat,
                                MTLPixelFormat.Depth32Float,
                                MTLPixelFormat.Invalid
                        ),
                        initialFunctions,
                        vertexDescriptor
                );

                if (!nativeWarmup && !halfDiffuseConsumer) {
                    sidecarScenePipelinesValid = warmSceneLinearPipelines(vertexDescriptor)
                            && warmMaterialPipelines(vertexDescriptor);
                }
                if (!utilityReceiver) {
                    boolean advancedPipelinesValid = warmAdvancedLightingPipelines(
                            vertexDescriptor, nativeWarmup ? colorFormat : null
                    );
                    nativeAdvancedPipelinesValid = !nativeWarmup || advancedPipelinesValid
                            && warmNativeTerrainShadow(vertexDescriptor);
                }
            }
        }
        this.isValid = allFunctionsValid
                && !MetalNativeBridge.isNullHandle(nativeWarmup ? withDepth : withoutDepth)
                && nativeAdvancedPipelinesValid
                && (!this.usesSodiumLightSidecar || !MetalNativeBridge.isNullHandle(withDepth))
                && (!this.usesSodiumLightSidecar
                || (sidecarSceneVariantsValid && sidecarScenePipelinesValid));
        if (measureNativeWarmup) {
            com.metallum.Metallum.LOGGER.info(
                    "METALLUM_NATIVE_TERRAIN_PSOS pipeline={} features=0x{} color={} states={} functions_ms={} pipeline_ms={}",
                    info.getLocation(), Integer.toHexString(canonical.terrainSpecialization().features()),
                    colorFormat, this.pipelines.size(), (pipelineStart - functionStart) / 1_000_000.0,
                    (System.nanoTime() - pipelineStart) / 1_000_000.0
            );
        }
    }

    boolean hasNativeAdvancedTerrainCoverage() {
        return isValid() && this.nativeAdvancedTerrainCoverage;
    }

    private ShaderFunctions createShaderFunctions(final ShaderVariantSource variant) {
        return new ShaderFunctions(
                this.device.getOrCompileFunction(variant.vertexMsl(), variant.vertexEntryPoint(),
                        variant.terrainSpecialization()),
                this.device.getOrCompileFunction(variant.fragmentMsl(), variant.fragmentEntryPoint(),
                        variant.terrainSpecialization()),
                variant.semanticOutput(),
                variant.terrainSpecialization() == null
                        ? GlassOpticsShader.blendMode(variant.fragmentMsl())
                        : NativeTerrainRaster.blendMode(variant.fragmentEntryPoint()),
                variant.terrainSpecialization()
        );
    }

    private boolean hasShaderFlavor(final HdrShaderFlavor flavor) {
        return this.shaderFunctions.containsKey(flavor) || this.deferredShaders.containsKey(flavor);
    }

    // Only called on the render thread by synchronized draw/attachment lookup.
    @Nullable
    private ShaderFunctions resolveShaderFunctions(final HdrShaderFlavor flavor) {
        ShaderFunctions existing = this.shaderFunctions.get(flavor);
        if (existing != null) return existing;
        DeferredShader deferred = this.deferredShaders.remove(flavor);
        if (deferred == null) return null;

        long started = System.nanoTime();
        try {
            ShaderFunctions compiled = createShaderFunctions(deferred.compile());
            if (!compiled.isValid()) throw new IllegalStateException("Metal rejected the deferred shader functions");
            this.shaderFunctions.put(flavor, compiled);
            com.metallum.Metallum.LOGGER.info(
                    "METALLUM_TERRAIN_DEFERRED_GLSL pipeline={} flavor={} elapsed_ms={}",
                    this.info.getLocation(), flavor, (System.nanoTime() - started) / 1_000_000.0);
            return compiled;
        } catch (ShaderCompileException | RuntimeException failure) {
            throw new IllegalStateException(
                    "Deferred " + flavor + " shader failed for pipeline " + this.info.getLocation(), failure);
        }
    }

    private boolean warmSceneLinearPipelines(final MTLVertexDescriptor vertexDescriptor) {
        if (!SceneLinearPreflightGate.shouldCompileSceneVariants() || !this.hdrRole.supportsSceneLinearFlavor()) {
            return true;
        }

        HdrShaderFlavor sceneFlavor = this.hdrRole.sceneLinearFlavor();
        ShaderFunctions sceneFunctions = this.shaderFunctions.get(sceneFlavor);
        if (sceneFunctions == null || !sceneFunctions.isValid()) {
            return false;
        }

        for (MTLPixelFormat depthFormat : List.of(MTLPixelFormat.Invalid, MTLPixelFormat.Depth32Float)) {
            PipelineKey key = new PipelineKey(
                    sceneFlavor,
                    MTLPixelFormat.RGBA16Float,
                    depthFormat,
                    MTLPixelFormat.Invalid
            );
            if (MetalNativeBridge.isNullHandle(compileAndCache(key, sceneFunctions, vertexDescriptor))) {
                if (!this.usesSodiumLightSidecar) {
                    SceneLinearPreflightGate.rejectSceneVariant(
                            "Metal rejected the prewarmed " + key + " pipeline state for " + this.info.getLocation()
                    );
                }
                return false;
            }
        }
        return true;
    }

    private boolean warmMaterialPipelines(final MTLVertexDescriptor vertexDescriptor) {
        if (!MetallumMaterialPreflightGate.shouldCompileMaterialVariants()
                || !this.hdrRole.supportsSceneLinearFlavor()) {
            return true;
        }
        ShaderFunctions materialFunctions = this.shaderFunctions.get(HdrShaderFlavor.METALLUM);
        if (materialFunctions == null || !materialFunctions.isValid() || materialFunctions.semanticOutput()) {
            MetallumMaterialPreflightGate.rejectMaterialVariant(
                    "METALLUM functions are unavailable or retained semantic output for " + this.info.getLocation()
            );
            return false;
        }
        for (MTLPixelFormat colorFormat : List.of(MTLPixelFormat.RGBA8Unorm, MTLPixelFormat.RGBA16Float)) {
            for (MTLPixelFormat depthFormat : List.of(MTLPixelFormat.Invalid, MTLPixelFormat.Depth32Float)) {
                PipelineKey key = new PipelineKey(
                        HdrShaderFlavor.METALLUM,
                        colorFormat,
                        depthFormat,
                        MTLPixelFormat.Invalid
                );
                if (MetalNativeBridge.isNullHandle(compileAndCache(key, materialFunctions, vertexDescriptor))) {
                    MetallumMaterialPreflightGate.rejectMaterialVariant(
                            "Metal rejected the prewarmed " + key + " pipeline state for "
                                    + this.info.getLocation()
                    );
                    return false;
                }
            }
        }
        return true;
    }

    private boolean warmNativeTerrainShadow(final MTLVertexDescriptor vertexDescriptor) {
        ShaderFunctions shadow = this.shaderFunctions.get(HdrShaderFlavor.SUN_SHADOW);
        if (shadow == null || SparseSolidMissCapture.requested(this.info)) {
            return true;
        }
        // The cascades attach an R8 dummy color target and a D32 depth texture.
        PipelineKey key = new PipelineKey(
                HdrShaderFlavor.SUN_SHADOW, MTLPixelFormat.R8Unorm,
                MTLPixelFormat.Depth32Float, MTLPixelFormat.Invalid
        );
        return !MetalNativeBridge.isNullHandle(compileAndCache(key, shadow, vertexDescriptor));
    }

    private boolean warmAdvancedLightingPipelines(final MTLVertexDescriptor vertexDescriptor,
                                                 final @Nullable MTLPixelFormat nativeSceneColor) {
        if (!AdvancedLightingPreflightGate.shouldCompileAdvancedVariants()) {
            return true;
        }
        // The world scene format is fixed at startup. Keep every native flavor,
        // including cache-only zero-sky and runtime Temporal transitions, in that format.
        List<MTLPixelFormat> colorFormats = nativeSceneColor == null
                ? List.of(MTLPixelFormat.RGBA8Unorm, MTLPixelFormat.RGBA16Float)
                : List.of(nativeSceneColor);
        List<MTLPixelFormat> depthFormats = nativeSceneColor == null
                ? List.of(MTLPixelFormat.Invalid, MTLPixelFormat.Depth32Float)
                : List.of(MTLPixelFormat.Depth32Float);
        for (HdrShaderFlavor flavor : List.of(
                HdrShaderFlavor.METALLUM_ADVANCED,
                HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL,
                HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY,
                HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY,
                HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE,
                HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY
        )) {
            ShaderFunctions advancedFunctions = this.shaderFunctions.get(flavor);
            if (advancedFunctions == null) {
                continue;
            }
            boolean expectedOutput = flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE
                    || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY
                    || flavor == HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL;
            if (!advancedFunctions.isValid() || advancedFunctions.semanticOutput() != expectedOutput) {
                AdvancedLightingPreflightGate.rejectAdvancedVariant(
                        flavor + " functions violate their auxiliary output contract for "
                                + this.info.getLocation()
                );
                return false;
            }
            Set<PipelineKey> batchFailures = null;
            if (nativeSceneColor == null && com.metallum.client.renderer.OptionalShaderWarmup.isActive()
                    && Boolean.parseBoolean(System.getProperty("metallum.preflight.parallelPso", "true"))) {
                batchFailures = warmAdvancedBatch(flavor, advancedFunctions, vertexDescriptor, depthFormats);
            }
            for (MTLPixelFormat colorFormat : colorFormats) {
                for (MTLPixelFormat depthFormat : depthFormats) {
                    PipelineKey key = new PipelineKey(
                            flavor,
                            colorFormat,
                            depthFormat,
                            MTLPixelFormat.Invalid
                    );
                    if (batchFailures != null && batchFailures.contains(key)
                            || MetalNativeBridge.isNullHandle(compileAndCache(key, advancedFunctions, vertexDescriptor))) {
                        if (flavor == HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY) {
                            com.metallum.Metallum.LOGGER.warn("Zero-sky PSO unavailable: {}", key);
                            continue;
                        }
                        if (HalfDiffuseRenderer.isConsumer(this.info)) {
                            throw new IllegalStateException("Metal rejected the half diffuse consumer " + key);
                        }
                        AdvancedLightingPreflightGate.rejectAdvancedVariant(
                                "Metal rejected the prewarmed " + key + " pipeline state for "
                                        + this.info.getLocation()
                        );
                        return false;
                    }
                }
            }
            if (nativeSceneColor != null && (flavor == HdrShaderFlavor.METALLUM_ADVANCED
                    || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE)) {
                warmWaterPipeline(flavor, advancedFunctions, vertexDescriptor, nativeSceneColor);
            }
        }
        return true;
    }

    private void warmWaterPipeline(final HdrShaderFlavor flavor, final ShaderFunctions functions,
                                   final MTLVertexDescriptor vertexDescriptor,
                                   final MTLPixelFormat color) {
        var terrain = functions.terrainSpecialization();
        boolean reactive = flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE;
        var blend = reactive ? GlassOpticsShader.BlendMode.PROGRAMMABLE : GlassOpticsShader.BlendMode.DUAL_SOURCE;
        if (terrain == null || terrain.pass() != 2
                || !MetalCrossShaderCompiler.isSodiumReflectionTerrainPipeline(this.info)
                || WaterReducedReflectionRenderer.capturePipeline(this.info)
                || functions.glassBlend() != blend || functions.semanticOutput() != reactive) {
            return;
        }
        // Retain all vertex inputs, reflection settings and blend state of the ordinary translucent PSO.
        var water = new NativeTerrainRaster.Specialization(terrain.features() | NativeTerrainRaster.WATER_ONLY,
                terrain.pass(), terrain.reflectionMode());
        // Temporal must keep programmable blending and the reactive mask attachment.
        String entry = reactive ? NativeTerrainRaster.TRANSLUCENT_REACTIVE : NativeTerrainRaster.TRANSLUCENT_DUAL;
        MemorySegment fragment = this.device.getOrCompileFunction("", entry, water);
        ShaderFunctions specialized = new ShaderFunctions(functions.vertex(), fragment, functions.semanticOutput(),
                functions.glassBlend(), water);
        PipelineKey key = PipelineKey.forWater(flavor, color, MTLPixelFormat.Depth32Float, MTLPixelFormat.Invalid);
        if (!specialized.isValid() || MetalNativeBridge.isNullHandle(compileAndCache(key, specialized, vertexDescriptor))) {
            com.metallum.Metallum.LOGGER.warn("Water-only PSO unavailable: {}", key);
        }
    }

    /** Submit at most four independent color/depth permutations; publication stays on the render thread. */
    private Set<PipelineKey> warmAdvancedBatch(final HdrShaderFlavor flavor, final ShaderFunctions functions,
                                   final MTLVertexDescriptor vertexDescriptor, final List<MTLPixelFormat> depthFormats) {
        var keys = new java.util.ArrayList<PipelineKey>(4);
        var descriptors = new java.util.ArrayList<MTLRenderPipelineDescriptor>(4);
        MemorySegment[] results = null;
        int installed = 0;
        try {
            boolean reactive = flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE
                    || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY;
            boolean temporal = flavor == HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL;
            MTLPixelFormat auxiliary = functions.semanticOutput()
                    ? reactive ? MTLPixelFormat.R8Unorm : temporal ? MTLPixelFormat.RGBA16Float : MTLPixelFormat.RGBA8Unorm
                    : MTLPixelFormat.Invalid;
            for (MTLPixelFormat color : List.of(MTLPixelFormat.RGBA8Unorm, MTLPixelFormat.RGBA16Float)) {
                for (MTLPixelFormat depth : depthFormats) {
                    PipelineKey key = new PipelineKey(flavor, color, depth, MTLPixelFormat.Invalid);
                    if (this.pipelines.containsKey(key)) continue;
                    MTLRenderPipelineDescriptor descriptor = createPipelineDescriptor(this.device, this.info,
                            functions.vertex(), functions.fragment(), vertexDescriptor, color, depth,
                            MTLPixelFormat.Invalid, auxiliary, reactive, false, false, functions.glassBlend());
                    if (descriptor == null) return null;
                    keys.add(key);
                    descriptors.add(descriptor);
                }
            }
            if (descriptors.isEmpty()) return Set.of();
            MemorySegment[] handles = descriptors.stream().map(MTLRenderPipelineDescriptor::handle).toArray(MemorySegment[]::new);
            results = MetalNativeBridge.makeRenderPipelineStatesBatch(this.device.metalDeviceHandle(), handles);
            if (results == null) return null; // Optional native API unavailable: existing serial path follows.
            var failures = new java.util.HashSet<PipelineKey>();
            for (int i = 0; i < results.length; i++) {
                MemorySegment handle = results[i];
                if (!MetalNativeBridge.isNullHandle(handle)) {
                    this.pipelines.put(keys.get(i), new OwnedPipelineHandle(handle,
                            this.info.getLocation().toString(), compilationCounter.incrementAndGet()));
                } else failures.add(keys.get(i));
                installed = i + 1;
            }
            return failures;
        } finally {
            if (results != null) {
                for (int i = installed; i < results.length; i++) {
                    if (!MetalNativeBridge.isNullHandle(results[i])) MetalNativeBridge.metallum_release_object(results[i]);
                }
            }
            for (MTLRenderPipelineDescriptor descriptor : descriptors) descriptor.close();
        }
    }

    private MemorySegment compileAndCache(
            final PipelineKey key,
            final ShaderFunctions functions,
            final MTLVertexDescriptor vertexDescriptor
    ) {
        OwnedPipelineHandle cached = this.pipelines.get(key);
        if (cached != null) {
            return cached.handle;
        }

        boolean reactive = key.flavor() == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE
                || key.flavor() == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY;
        boolean temporalL6 = key.flavor() == HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL;
        MTLPixelFormat auxiliaryFormat = functions.semanticOutput()
                ? reactive ? MTLPixelFormat.R8Unorm
                : temporalL6 ? MTLPixelFormat.RGBA16Float
                : MTLPixelFormat.RGBA8Unorm
                : MTLPixelFormat.Invalid;
        int compileId = compilationCounter.incrementAndGet();
        com.metallum.Metallum.LOGGER.debug(
                "Pipeline compile call: name={}, compilationId={}, key=(flavor={}, color={}, depth={}, stencil={}), semanticAttachmentFormat={}",
                this.info.getLocation(), compileId, key.flavor(), key.colorFormat(), key.depthFormat(), key.stencilFormat(),
                auxiliaryFormat
        );

        MemorySegment pipeline = createPipeline(
                this.device,
                this.info,
                functions.vertex(),
                functions.fragment(),
                vertexDescriptor,
                key.colorFormat(),
                key.depthFormat(),
                key.stencilFormat(),
                auxiliaryFormat,
                reactive,
                key.flavor() == HdrShaderFlavor.SUN_SHADOW,
                key.signedMetalLab(),
                functions.glassBlend()
        );
        if (MetalNativeBridge.isNullHandle(pipeline)) {
            return MemorySegment.NULL;
        }

        this.pipelines.put(
                key,
                new OwnedPipelineHandle(pipeline, this.info.getLocation().toString(), compileId)
        );
        com.metallum.Metallum.LOGGER.debug(
                "Pipeline cached: name={}, flavor={}, compilationId={}, handle=0x{}",
                this.info.getLocation(), key.flavor(), compileId, Long.toHexString(pipeline.address())
        );
        return pipeline;
    }

    private static MemorySegment createPipeline(
            final MetalDevice device,
            final RenderPipeline info,
            final MemorySegment vertexFunction,
            final MemorySegment fragmentFunction,
            final MTLVertexDescriptor vertexDescriptor,
            final MTLPixelFormat colorFormat,
            final MTLPixelFormat depthFormat,
            final MTLPixelFormat stencilFormat,
            final MTLPixelFormat auxiliaryFormat,
            final boolean reactiveOutput,
            final boolean shadowDepthOnly,
            final boolean signedMetalLab,
            final GlassOpticsShader.BlendMode glassBlend
    ) {
        try (MTLRenderPipelineDescriptor descriptor = createPipelineDescriptor(device, info, vertexFunction, fragmentFunction, vertexDescriptor, colorFormat, depthFormat, stencilFormat, auxiliaryFormat, reactiveOutput, shadowDepthOnly, signedMetalLab, glassBlend)) {
            return descriptor == null ? MemorySegment.NULL
                    : MetalNativeBridge.metallum_MTLDevice_makeRenderPipelineState(device.metalDeviceHandle(), descriptor.handle());
        }
    }

    private static MTLRenderPipelineDescriptor createPipelineDescriptor(
            final MetalDevice device,
            final RenderPipeline info,
            final MemorySegment vertexFunction,
            final MemorySegment fragmentFunction,
            final MTLVertexDescriptor vertexDescriptor,
            final MTLPixelFormat colorFormat,
            final MTLPixelFormat depthFormat,
            final MTLPixelFormat stencilFormat,
            final MTLPixelFormat auxiliaryFormat,
            final boolean reactiveOutput,
            final boolean shadowDepthOnly,
            final boolean signedMetalLab,
            final GlassOpticsShader.BlendMode glassBlend
    ) {
        if (MetalNativeBridge.isNullHandle(vertexFunction) || MetalNativeBridge.isNullHandle(fragmentFunction)) return null;
        ColorTargetState colorTarget = info.getColorTargetState();
        Optional<BlendFunction> blendFunction = colorTarget == null
                ? Optional.empty()
                : colorTarget.blendFunction().map(function -> resolveBlendFunctionForAttachment(
                        info.getLocation(),
                        colorFormat,
                        function
                ));
        long writeMask = shadowDepthOnly
                ? MTLColorWriteMask.None.value
                : colorTarget == null
                        ? MTLColorWriteMask.All.value
                        : MTLColorWriteMask.from(colorTarget.writeMask());

        MTLRenderPipelineDescriptor pipelineDesc = new MTLRenderPipelineDescriptor();
        try {
            pipelineDesc.setCompiledFunctions(vertexFunction, fragmentFunction);
            pipelineDesc.setVertexDescriptor(vertexDescriptor);
            pipelineDesc.setAttachmentFormats(
                    colorFormat,
                    auxiliaryFormat,
                    depthFormat,
                    stencilFormat
            );
            if (SparseSolidMissCapture.requested(info)) {
                SparseSolidMissCapture.setFormats(pipelineDesc.handle(), SparseSolidMissCapture.erase(info));
            }

            if (signedMetalLab && !com.metallum.client.metal.render.bridge.SignedMetalLabNative
                    .setAttachmentFormats(pipelineDesc.handle())) {
                pipelineDesc.close();
                return null;
            }

            if (glassBlend == GlassOpticsShader.BlendMode.PROGRAMMABLE) {
                pipelineDesc.disableBlending(0, writeMask);
            } else if (blendFunction.isPresent()) {
                var function = blendFunction.get();
                boolean dualSource = glassBlend == GlassOpticsShader.BlendMode.DUAL_SOURCE;
                pipelineDesc.setBlendState(
                        0,
                        dualSource ? MTLBlendFactor.One : MTLBlendFactor.from(function.color().sourceFactor()),
                        dualSource ? MTLBlendFactor.Source1Color : MTLBlendFactor.from(function.color().destFactor()),
                        MTLBlendOperation.from(function.color().op()),
                        MTLBlendFactor.from(function.alpha().sourceFactor()),
                        MTLBlendFactor.from(function.alpha().destFactor()),
                        MTLBlendOperation.from(function.alpha().op()),
                        writeMask
                );
            } else {
                pipelineDesc.disableBlending(0, writeMask);
            }
            if (auxiliaryFormat != MTLPixelFormat.Invalid) {
                if (reactiveOutput) {
                    // The depth-tested opaque surface or the final back-to-front translucent
                    // surface owns the per-pixel material weight. Diagnostic composition later
                    // performs the required max merge; blending this terrain MRT is redundant
                    // and measurably expensive on Apple tile GPUs.
                    pipelineDesc.disableBlending(1, MTLColorWriteMask.Red.value);
                } else {
                    pipelineDesc.disableBlending(1, MTLColorWriteMask.All.value);
                }
            }

            return pipelineDesc;
        } catch (RuntimeException | Error failure) {
            pipelineDesc.close();
            throw failure;
        }
    }

    static BlendFunction resolveBlendFunctionForAttachment(
            final Identifier pipelineLocation,
            final MTLPixelFormat colorFormat,
            final BlendFunction function
    ) {
        // Mojang's loading logo intentionally uses additive blending into the
        // vanilla RGBA8 target. UNORM saturation turns the opaque white texels
        // white; an FP16 target preserves the over-range red background and
        // visibly tints the logo pink. Use ordinary straight-alpha blending
        // only for this pipeline on FP16 attachments so the loading overlay
        // retains its white logo and smooth fade without affecting other
        // additive effects.
        if (colorFormat == MTLPixelFormat.RGBA16Float
                && MOJANG_LOGO_PIPELINE.equals(pipelineLocation)
                && BlendFunction.LIGHTNING.equals(function)) {
            return BlendFunction.TRANSLUCENT;
        }
        return function;
    }

    @Override
    public boolean isValid() {
        return this.isValid;
    }

    List<ResourceBinding> resources() {
        return this.resources;
    }

    long allResourceMask() {
        return this.allResourceMask;
    }

    @Nullable
    ResourceBinding resource(final String name) {
        return this.resourcesByName.get(name);
    }

    @Nullable
    ResourceBinding resource(final int bindingIndex) {
        if (bindingIndex < 0 || bindingIndex >= this.resourcesByBindingIndex.length) {
            return null;
        }
        return this.resourcesByBindingIndex[bindingIndex];
    }

    int firstAvailableVertexBufferSlot() {
        return this.firstAvailableVertexBufferSlot;
    }

    boolean usesSodiumLightSidecar() {
        return this.usesSodiumLightSidecar;
    }

    int sodiumLightSidecarBufferSlot() {
        if (!this.usesSodiumLightSidecar) {
            throw new IllegalStateException("Pipeline does not use the Sodium light sidecar: " + this.info.getLocation());
        }
        return this.sodiumLightSidecarBufferSlot;
    }

    float depthBiasScaleFactor() {
        return this.depthBiasScaleFactor;
    }

    float depthBiasConstant() {
        return this.depthBiasConstant;
    }

    MemorySegment getDepthStencilState() {
        return this.depthStencilState;
    }

    public synchronized MemorySegment getNativePipeline(
            final MTLPixelFormat colorFormat,
            final MTLPixelFormat depthFormat,
            final MTLPixelFormat stencilFormat,
            final boolean materialSceneAttachment
    ) {
        if (this.closed) {
            throw new IllegalStateException("Pipeline has been closed: " + this.info.getLocation());
        }
        HdrShaderFlavor flavor = selectFlavor(colorFormat, materialSceneAttachment);
        validateG5TerrainDraw(flavor, materialSceneAttachment);
        ShaderFunctions functions = resolveShaderFunctions(flavor);
        if (functions == null || !functions.isValid()) {
            throw new IllegalStateException(
                    "Shader flavor " + flavor + " is unavailable for pipeline " + this.info.getLocation()
            );
        }
        logFlavorSelectionOnce(flavor, colorFormat);

        PipelineKey key = new PipelineKey(flavor, colorFormat, depthFormat, stencilFormat);
        OwnedPipelineHandle owned = this.pipelines.get(key);
        if (owned != null) {
            return owned.handle;
        }

        MemorySegment pipeline;
        try (MTLVertexDescriptor vertexDescriptor = buildVertexDescriptor(this.info, this.firstAvailableVertexBufferSlot)) {
            pipeline = compileAndCache(key, functions, vertexDescriptor);
        }

        if (MetalNativeBridge.isNullHandle(pipeline)) {
            throw new IllegalStateException(
                    String.format("Failed to compile native pipeline variant: name=%s, color=%s, depth=%s, stencil=%s",
                            this.info.getLocation(), colorFormat, depthFormat, stencilFormat)
            );
        }
        return pipeline;
    }

    /** Lookup only: unavailable or not prewarmed variants always fall back to FULL. */
    synchronized MemorySegment getPrewarmedZeroSkyPipeline(final MTLPixelFormat color,
            final MTLPixelFormat depth, final MTLPixelFormat stencil, final boolean materialSceneAttachment) {
        if (this.closed || !this.device.isCelestialTerrainEnvironmentActive()
                || selectFlavor(color, materialSceneAttachment) != HdrShaderFlavor.METALLUM_ADVANCED)
            return MemorySegment.NULL;
        OwnedPipelineHandle owned = this.pipelines.get(new PipelineKey(
                HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY, color, depth, stencil));
        if (owned == null) {
            return MemorySegment.NULL;
        }
        logFlavorSelectionOnce(HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY, color);
        return owned.handle;
    }

    /** Only a proven batch in the main Advanced world pass may use this optional, prewarmed PSO. */
    synchronized MemorySegment getPrewarmedWaterPipeline(final MTLPixelFormat color,
            final MTLPixelFormat depth, final MTLPixelFormat stencil, final boolean materialSceneAttachment) {
        if (this.closed || !materialSceneAttachment || SunShadowRenderer.isRendering()
                || PlanarReflectionRenderer.isRendering()) {
            return MemorySegment.NULL;
        }
        HdrShaderFlavor flavor = selectFlavor(color, materialSceneAttachment);
        if (flavor != HdrShaderFlavor.METALLUM_ADVANCED
                && flavor != HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE) return MemorySegment.NULL;
        OwnedPipelineHandle owned = this.pipelines.get(PipelineKey.forWater(flavor, color, depth, stencil));
        if (owned == null) return MemorySegment.NULL;
        validateG5TerrainDraw(flavor, materialSceneAttachment);
        if (!this.waterOnlyDrawLogged) {
            this.waterOnlyDrawLogged = true;
            com.metallum.Metallum.LOGGER.info("NATIVE_TERRAIN_WATER_ONLY_DRAW pipeline={} flavor={} color={}",
                    this.info.getLocation(), flavor, color);
        }
        return owned.handle;
    }

    /** Install a separately compiled canonical lab writer; ordinary functions and PSOs stay intact. */
    java.util.Set<HdrShaderFlavor> signedMetalLabPreflightFlavors() {
        return java.util.Set.copyOf(this.shaderFunctions.keySet());
    }

    boolean hasSignedMetalLabWriter(HdrShaderFlavor flavor) {
        return this.signedMetalLabFunctions.containsKey(flavor);
    }

    synchronized boolean installSignedMetalLabVariant(final HdrShaderFlavor flavor, final ShaderVariantSource variant) {
        if (this.closed || !com.metallum.client.metal.render.bridge.SignedMetalLabNative.requested()
                || this.signedMetalLabFunctions.containsKey(flavor)
                || this.pipelines.keySet().stream().anyMatch(key -> key.signedMetalLab() && key.flavor() == flavor)
                || !this.resources.equals(variant.resources())
                || variant.signedMetalLabWriterKind() == null
                || variant.signedMetalLabWriterKind() == SignedMetalLabWriterKind.NONE
                || !SignedMetalLabOutputs.hasOutputs(variant.fragmentMsl())) return false;
        ShaderFunctions base = this.shaderFunctions.get(flavor);
        if (base == null || base.semanticOutput() != variant.semanticOutput()) return false;
        if (variant.signedMetalLabWriterKind() == SignedMetalLabWriterKind.GEOMETRY_NEUTRAL_METAL) {
            var mapping = SignedMetalLabRasterEvidence.mapping(variant.vertexMsl());
            if (mapping == null || (this.signedMetalLabProducerMapping != null
                    && this.signedMetalLabProducerMapping != mapping)) return false;
            this.signedMetalLabProducerMapping = mapping;
        }
        MemorySegment vertex = this.device.getOrCompileFunction(variant.vertexMsl(),variant.vertexEntryPoint());
        if (!MetalPipelineSupport.sameHandle(vertex,base.vertex())) return false;
        ShaderFunctions functions = new ShaderFunctions(vertex,
                this.device.getOrCompileFunction(variant.fragmentMsl(),variant.fragmentEntryPoint()),
                variant.semanticOutput(), GlassOpticsShader.BlendMode.DEFAULT);
        if (!functions.isValid()) return false;
        this.signedMetalLabFunctions.put(flavor,functions);
        this.signedMetalLabWriterKinds.put(flavor,variant.signedMetalLabWriterKind());
        return true;
    }

    /** Must be used for EVERY draw while sidecars are attached, including unsupported writers.
     * Missing lab writer keeps a compatible base shader with lab attachment formats; caller must
     * cancel that frame's blur. It must never substitute an ordinary-format cached PSO in this pass.
     */
    synchronized MemorySegment getSignedMetalLabPipeline(final MTLPixelFormat colorFormat,
            final MTLPixelFormat depthFormat, final MTLPixelFormat stencilFormat,
            final boolean materialSceneAttachment, final boolean actualHdrMode) {
        if (this.closed || !actualHdrMode || colorFormat != MTLPixelFormat.RGBA16Float
                || !com.metallum.client.metal.render.bridge.SignedMetalLabNative.requested()) return MemorySegment.NULL;
        HdrShaderFlavor flavor = selectFlavor(colorFormat,materialSceneAttachment);
        if (flavor == HdrShaderFlavor.SUN_SHADOW) return MemorySegment.NULL;
        validateG5TerrainDraw(flavor,materialSceneAttachment);
        return getSignedMetalLabPipelineForFlavor(flavor, colorFormat, depthFormat, stencilFormat);
    }

    private MemorySegment getSignedMetalLabPipelineForFlavor(HdrShaderFlavor flavor, MTLPixelFormat colorFormat,
            MTLPixelFormat depthFormat, MTLPixelFormat stencilFormat) {
        ShaderFunctions functions = this.signedMetalLabFunctions.getOrDefault(flavor,this.shaderFunctions.get(flavor));
        if (functions == null || !functions.isValid()) return MemorySegment.NULL;
        PipelineKey key = new PipelineKey(flavor,colorFormat,depthFormat,stencilFormat,
                MTLPixelFormat.RGBA16Float,MTLPixelFormat.R16Uint);
        OwnedPipelineHandle cached = this.pipelines.get(key);
        if (cached != null) return cached.handle;
        try (MTLVertexDescriptor descriptor = buildVertexDescriptor(this.info,this.firstAvailableVertexBufferSlot)) {
            return compileAndCache(key,functions,descriptor);
        }
    }

    /** Cold preflight cannot select flavors using the inactive world-pass flag. Compile every
     * stored lab variant explicitly; all actual draw lookups remain cache-only. */
    synchronized boolean preflightAllSignedMetalLabPipelines() {
        if (this.closed || this.signedMetalLabFunctions.isEmpty()) return false;
        for (HdrShaderFlavor flavor : this.signedMetalLabFunctions.keySet()) {
            if (flavor == HdrShaderFlavor.SUN_SHADOW) continue;
            if (MetalNativeBridge.isNullHandle(getSignedMetalLabPipelineForFlavor(flavor,
                    MTLPixelFormat.RGBA16Float, MTLPixelFormat.Depth32Float, MTLPixelFormat.Invalid))) return false;
        }
        return true;
    }

    SignedMetalLabRasterParams.EmittedClipMapping signedMetalLabProducerMapping() {
        return this.signedMetalLabProducerMapping;
    }

    /** Draw-time lookup only: all lab PSOs are created at explicit cold generation preflight. */
    synchronized MemorySegment getPreflightedSignedMetalLabPipeline(final MTLPixelFormat colorFormat,
            final MTLPixelFormat depthFormat, final MTLPixelFormat stencilFormat,
            final boolean materialSceneAttachment) {
        if (this.closed || !hasSignedMetalLabWriter(colorFormat, materialSceneAttachment)) return MemorySegment.NULL;
        PipelineKey key = new PipelineKey(selectFlavor(colorFormat, materialSceneAttachment),
                colorFormat, depthFormat, stencilFormat, MTLPixelFormat.RGBA16Float, MTLPixelFormat.R16Uint);
        OwnedPipelineHandle cached = this.pipelines.get(key);
        return cached == null ? MemorySegment.NULL : cached.handle;
    }

    SignedMetalLabWriterKind signedMetalLabWriterKind(final MTLPixelFormat colorFormat, final boolean materialSceneAttachment) {
        return this.signedMetalLabWriterKinds.getOrDefault(selectFlavor(colorFormat,materialSceneAttachment),
                SignedMetalLabWriterKind.NONE);
    }

    boolean hasSignedMetalLabWriter(final MTLPixelFormat colorFormat, final boolean materialSceneAttachment) {
        return this.signedMetalLabFunctions.containsKey(selectFlavor(colorFormat,materialSceneAttachment));
    }

    /**
     * G5 installs a version-locked compact-position carrier before pipeline selection. The main
     * material terrain draw needs an Advanced flavor to sample GI. SUN_SHADOW and the
     * base scene-linear flavor ignore the spare bits. Live Geometry mirrors and a
     * temporarily inactive Advanced world pass can use the base position decode.
     */
    private void validateG5TerrainDraw(
            final HdrShaderFlavor flavor,
            final boolean materialSceneAttachment
    ) {
        if (!GiReceiverRuntime.isRequested()
                || !SodiumLightSidecarMslPatcher.isTarget(this.info)) {
            return;
        }
        // The depth-only L4 caster consumes neither compact light nor authored alpha and has
        // no color fallback to restore.  It must remain available while the same shared Sodium
        // geometry is replayed into cascades.
        if (flavor == HdrShaderFlavor.SUN_SHADOW) {
            return;
        }
        GiReceiverRuntime.Admission admission = GiReceiverRuntime.admission();
        if (PlanarReflectionRenderer.isRendering()) {
            if (GiLiveRuntime.isRequested() && PlanarReflectionRenderer.isRenderingGeometryBase()
                    && flavor == HdrShaderFlavor.METALLUM) {
                return;
            }
            admission.reportInvalid("G5 reflected terrain draw is outside the receiver workload");
            throw new IllegalStateException("G5 rejected a reflected terrain draw");
        }
        boolean mainMaterialTerrain = materialSceneAttachment
                && this.device.isMaterialWorldPassActive();
        if (mainMaterialTerrain && !isG5CompatibleFlavor(flavor)) {
            // A resource reload can temporarily turn off the Advanced world pass.
            // The base draw binds no GI. Invalidating the shared carrier here would
            // also disable every later Advanced draw, even after a successful reload.
            if (isInactiveLiveGiPass(flavor, GiLiveRuntime.isRequested(),
                    this.device.isAdvancedLightingWorldPassActive())) return;
            admission.reportInvalid("G5 terrain selected an incompatible shader flavor " + flavor);
            return;
        }
    }

    static boolean isInactiveLiveGiPass(HdrShaderFlavor flavor, boolean live, boolean advancedWorldPass) {
        return live && !advancedWorldPass && flavor == HdrShaderFlavor.METALLUM;
    }

    static boolean isG5CompatibleFlavor(final HdrShaderFlavor flavor) {
        return flavor == HdrShaderFlavor.METALLUM_ADVANCED
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY;
    }

    boolean selectsG5TerrainReceiver(
            final MTLPixelFormat colorFormat,
            final boolean materialSceneAttachment
    ) {
        if (!GiReceiverRuntime.isRequested()
                || !materialSceneAttachment
                || !this.device.isMaterialWorldPassActive()
                || !(SodiumLightSidecarMslPatcher.isTarget(this.info)
                        || (GiLiveRuntime.isRequested() && NativeTerrainRaster.isVanillaTerrain(this.info)))
                || SunShadowRenderer.isRendering()
                || PlanarReflectionRenderer.isRendering()) {
            return false;
        }
        return isG5CompatibleFlavor(selectFlavor(colorFormat, true));
    }

    /**
     * Identifies the pinned main-terrain draw whose vertex function may consume either shared
     * compact-position carrier. This is a stable layout predicate: a terminal runtime safety
     * transition disables parameters but must not change the selected shader or resource ABI.
     */
    boolean selectsCompactPositionCarrierConsumer(
            final MTLPixelFormat colorFormat,
            final boolean materialSceneAttachment
    ) {
        if ((!GiReceiverRuntime.isRequested() && !VertexReflectionExperiment.isLayoutEnabled())
                || !materialSceneAttachment
                || !this.device.isMaterialWorldPassActive()
                || !SodiumLightSidecarMslPatcher.isTarget(this.info)
                || SunShadowRenderer.isRendering()
                || PlanarReflectionRenderer.isRendering()) {
            return false;
        }
        return isG5CompatibleFlavor(selectFlavor(colorFormat, true));
    }

    boolean usesThinShadowAtlas() {
        if (!SunShadowRenderer.isRendering()) return false;
        var functions = this.shaderFunctions.get(HdrShaderFlavor.SUN_SHADOW);
        var terrain = functions == null ? null : functions.terrainSpecialization();
        return terrain != null && terrain.usesThinSss();
    }

    boolean selectsTerrainLightingPipeline() {
        return SodiumLightSidecarMslPatcher.isTarget(this.info) || NativeTerrainRaster.isVanillaTerrain(this.info);
    }

    private HdrShaderFlavor selectFlavor(
            final MTLPixelFormat colorFormat,
            final boolean materialSceneAttachment
    ) {
        if (WaterReducedReflectionRenderer.isHiZReceiverPipeline(this.info) || HalfDiffuseRenderer.isCapture(this.info)) {
            return HdrShaderFlavor.METALLUM_ADVANCED;
        }
        if (HalfDiffuseRenderer.isConsumer(this.info)) {
            return this.device.isL8ReactiveWorldPassActive()
                    ? HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE : HdrShaderFlavor.METALLUM_ADVANCED;
        }
        if (SunShadowRenderer.isRendering()
                && hasShaderFlavor(HdrShaderFlavor.SUN_SHADOW)) {
            return HdrShaderFlavor.SUN_SHADOW;
        }
        if (this.stylesVisibleClouds && this.device.isMaterialWorldPassActive()
                && (materialSceneAttachment || colorFormat == MTLPixelFormat.RGBA16Float
                || PlanarReflectionRenderer.isRenderingCloudDraw())) {
            return HdrShaderFlavor.METALLUM;
        }
        if (PlanarReflectionRenderer.isRenderingGeometryBase()
                && SodiumLightSidecarMslPatcher.isTarget(this.info)
                && hasShaderFlavor(HdrShaderFlavor.METALLUM)) {
            // The base Sodium shader decodes scene-linear color and masks position spare bits.
            // A mirror reads only those legacy material inputs and never runs the GI receiver.
            return HdrShaderFlavor.METALLUM;
        }
        if (materialSceneAttachment && this.device.isMaterialWorldPassActive()) {
            if (this.hdrRole.supportsSceneLinearFlavor()) {
                return selectMaterialWorldFlavor(
                        this.device.isAdvancedLightingWorldPassActive(),
                        hasShaderFlavor(HdrShaderFlavor.METALLUM_ADVANCED),
                        this.device.isAmbientOnlyTerrainSpecializationActive(),
                        hasShaderFlavor(HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY),
                        this.device.isL6TemporalWorldPassActive(),
                        hasShaderFlavor(HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL),
                        this.device.isL8ReactiveWorldPassActive(),
                        hasShaderFlavor(HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE),
                        hasShaderFlavor(HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY)
                );
            }
        }
        boolean rgba16Float = colorFormat == MTLPixelFormat.RGBA16Float;
        HdrShaderFlavor flavor = selectLegacyGenerationFlavor(
                this.hdrRole,
                this.device.isLegacyHdrSemanticGenerationActive(),
                materialSceneAttachment,
                SceneLinearPreflightGate.isActive(),
                rgba16Float,
                hasShaderFlavor(HdrShaderFlavor.LEGACY_HDR_SEMANTIC)
        );
        if (rgba16Float
                && SceneLinearPreflightGate.isActive()
                && this.hdrRole == HdrPipelinePolicy.Role.UNKNOWN
                && UNKNOWN_FP16_PIPELINES_LOGGED.add(this.info.getLocation().toString())) {
            com.metallum.Metallum.LOGGER.warn(
                    "Unclassified pipeline {} is rendering to an FP16 attachment; Phase A keeps the LEGACY shader flavor",
                    this.info.getLocation()
            );
        }
        return flavor;
    }

    static HdrShaderFlavor selectMaterialWorldFlavor(
            final boolean advancedFrameActive,
            final boolean advancedVariantAvailable
    ) {
        return selectMaterialWorldFlavor(
                advancedFrameActive, advancedVariantAvailable, false, false, false, false, false, false, false
        );
    }

    static HdrShaderFlavor selectMaterialWorldFlavor(
            final boolean advancedFrameActive,
            final boolean advancedVariantAvailable,
            final boolean reactiveFrameActive,
            final boolean reactiveVariantAvailable
    ) {
        return selectMaterialWorldFlavor(
                advancedFrameActive,
                advancedVariantAvailable,
                false,
                false,
                false,
                false,
                reactiveFrameActive,
                reactiveVariantAvailable,
                false
        );
    }

    static HdrShaderFlavor selectMaterialWorldFlavor(
            final boolean advancedFrameActive,
            final boolean advancedVariantAvailable,
            final boolean ambientSpecializationActive,
            final boolean ambientVariantAvailable,
            final boolean reactiveFrameActive,
            final boolean reactiveVariantAvailable,
            final boolean reactiveAmbientVariantAvailable
    ) {
        return selectMaterialWorldFlavor(
                advancedFrameActive,
                advancedVariantAvailable,
                ambientSpecializationActive,
                ambientVariantAvailable,
                false,
                false,
                reactiveFrameActive,
                reactiveVariantAvailable,
                reactiveAmbientVariantAvailable
        );
    }

    static HdrShaderFlavor selectMaterialWorldFlavor(
            final boolean advancedFrameActive,
            final boolean advancedVariantAvailable,
            final boolean ambientSpecializationActive,
            final boolean ambientVariantAvailable,
            final boolean temporalFrameActive,
            final boolean temporalVariantAvailable,
            final boolean reactiveFrameActive,
            final boolean reactiveVariantAvailable,
            final boolean reactiveAmbientVariantAvailable
    ) {
        if (advancedFrameActive && advancedVariantAvailable) {
            if (temporalFrameActive && temporalVariantAvailable) {
                return HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL;
            }
            if (reactiveFrameActive && reactiveVariantAvailable) {
                if (ambientSpecializationActive && reactiveAmbientVariantAvailable) {
                    return HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY;
                }
                return HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE;
            }
            if (ambientSpecializationActive && ambientVariantAvailable) {
                return HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY;
            }
            return HdrShaderFlavor.METALLUM_ADVANCED;
        }
        return HdrShaderFlavor.METALLUM;
    }

    boolean selectsAdvancedLighting(
            final MTLPixelFormat colorFormat,
            final boolean materialSceneAttachment
    ) {
        HdrShaderFlavor flavor = selectFlavor(colorFormat, materialSceneAttachment);
        return flavor == HdrShaderFlavor.METALLUM_ADVANCED
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY;
    }

    static HdrShaderFlavor selectLegacyGenerationFlavor(
            final HdrPipelinePolicy.Role role,
            final boolean legacyHdrGeneration,
            final boolean sceneColorAttachment,
            final boolean sceneLinearActive,
            final boolean rgba16Float,
            final boolean semanticVariantAvailable
    ) {
        if (!legacyHdrGeneration || !sceneColorAttachment) {
            return HdrShaderFlavor.LEGACY;
        }
        if (sceneLinearActive && rgba16Float) {
            return HdrPipelinePolicy.selectFlavor(role, true, true);
        }
        return role == HdrPipelinePolicy.Role.SCENE_RASTER && semanticVariantAvailable
                ? HdrShaderFlavor.LEGACY_HDR_SEMANTIC
                : HdrShaderFlavor.LEGACY;
    }

    private void logFlavorSelectionOnce(
            final HdrShaderFlavor flavor,
            final MTLPixelFormat colorFormat
    ) {
        int colorFormatOrdinal = colorFormat.ordinal();
        if (colorFormatOrdinal >= Long.SIZE) {
            throw new IllegalStateException("Too many Metal pixel formats for the flavor selection log mask");
        }

        long colorFormatBit = 1L << colorFormatOrdinal;
        long loggedColorFormats = switch (flavor) {
            case LEGACY -> this.legacyColorFormatsLogged;
            case LEGACY_HDR_SEMANTIC -> this.legacyHdrSemanticColorFormatsLogged;
            case SCENE_RASTER_LINEAR -> this.sceneRasterColorFormatsLogged;
            case SCENE_POST_LINEAR -> this.scenePostColorFormatsLogged;
            case METALLUM -> this.materialColorFormatsLogged;
            case METALLUM_ADVANCED -> this.advancedMaterialColorFormatsLogged;
            case METALLUM_ADVANCED_ZERO_SKY -> this.zeroSkyMaterialColorFormatsLogged;
            case METALLUM_ADVANCED_L6_TEMPORAL -> this.temporalL6MaterialColorFormatsLogged;
            case METALLUM_ADVANCED_AMBIENT_ONLY -> this.advancedAmbientMaterialColorFormatsLogged;
            case METALLUM_ADVANCED_REACTIVE -> this.reactiveMaterialColorFormatsLogged;
            case METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY -> this.reactiveAmbientMaterialColorFormatsLogged;
            case SUN_SHADOW -> this.sunShadowColorFormatsLogged;
        };
        if ((loggedColorFormats & colorFormatBit) != 0L) {
            return;
        }

        switch (flavor) {
            case LEGACY -> this.legacyColorFormatsLogged |= colorFormatBit;
            case LEGACY_HDR_SEMANTIC -> this.legacyHdrSemanticColorFormatsLogged |= colorFormatBit;
            case SCENE_RASTER_LINEAR -> this.sceneRasterColorFormatsLogged |= colorFormatBit;
            case SCENE_POST_LINEAR -> this.scenePostColorFormatsLogged |= colorFormatBit;
            case METALLUM -> this.materialColorFormatsLogged |= colorFormatBit;
            case METALLUM_ADVANCED -> this.advancedMaterialColorFormatsLogged |= colorFormatBit;
            case METALLUM_ADVANCED_ZERO_SKY -> this.zeroSkyMaterialColorFormatsLogged |= colorFormatBit;
            case METALLUM_ADVANCED_L6_TEMPORAL -> this.temporalL6MaterialColorFormatsLogged |= colorFormatBit;
            case METALLUM_ADVANCED_AMBIENT_ONLY -> this.advancedAmbientMaterialColorFormatsLogged |= colorFormatBit;
            case METALLUM_ADVANCED_REACTIVE -> this.reactiveMaterialColorFormatsLogged |= colorFormatBit;
            case METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY -> this.reactiveAmbientMaterialColorFormatsLogged |= colorFormatBit;
            case SUN_SHADOW -> this.sunShadowColorFormatsLogged |= colorFormatBit;
        }
        var functions = this.shaderFunctions.get(flavor);
        if (functions != null && functions.terrainSpecialization() != null) {
            var specialization = functions.terrainSpecialization();
            com.metallum.Metallum.LOGGER.info(
                    "NATIVE_TERRAIN_DRAW pipeline={} flavor={} color={} pass={} features=0x{}",
                    this.info.getLocation(), flavor, colorFormat, specialization.pass(),
                    Integer.toHexString(specialization.features())
            );
        }
        com.metallum.Metallum.LOGGER.debug(
                "HDR shader flavor selected: pipeline={}, role={}, colorAttachment={}, flavor={}",
                this.info.getLocation(), this.hdrRole, colorFormat, flavor
        );
    }

    MTLCullMode cullMode() {
        return this.cullMode;
    }

    MTLTriangleFillMode fillMode() {
        return this.fillMode;
    }

    MTLPrimitiveType topology() {
        return this.topology;
    }

    int vertexBufferCount() {
        return this.vertexBufferCount;
    }

    synchronized boolean semanticOutput(
            final MTLPixelFormat colorFormat,
            final boolean materialSceneAttachment
    ) {
        ShaderFunctions functions = resolveShaderFunctions(selectFlavor(colorFormat, materialSceneAttachment));
        return functions != null && functions.semanticOutput();
    }

    boolean reactiveOutput(
            final MTLPixelFormat colorFormat,
            final boolean materialSceneAttachment
    ) {
        HdrShaderFlavor flavor = selectFlavor(colorFormat, materialSceneAttachment);
        return flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY;
    }

    boolean l6TemporalOutput(
            final MTLPixelFormat colorFormat,
            final boolean materialSceneAttachment
    ) {
        return selectFlavor(colorFormat, materialSceneAttachment)
                == HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL;
    }

    boolean sceneColorRole() {
        return this.declaresSceneColor;
    }

    boolean selectsStyledClouds(MTLPixelFormat colorFormat, boolean materialSceneAttachment) {
        return this.stylesVisibleClouds
                && selectFlavor(colorFormat, materialSceneAttachment) == HdrShaderFlavor.METALLUM;
    }

    boolean steppedCloudMesh() {
        return this.steppedCloudMesh;
    }

    boolean shouldSuppressUnsupportedMaterialDraw(
            final boolean materialGenerationActive,
            final boolean sceneColorAttachment,
            final boolean displaySdrAttachment
    ) {
        return shouldSuppressUnsupportedMaterialDraw(
                materialGenerationActive,
                sceneColorAttachment,
                displaySdrAttachment,
                this.hdrRole,
                hasShaderFlavor(HdrShaderFlavor.METALLUM)
                        || (HalfDiffuseRenderer.isConsumer(this.info)
                        && this.shaderFunctions.containsKey(HdrShaderFlavor.METALLUM_ADVANCED)
                        && this.shaderFunctions.containsKey(HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE)),
                MetallumMaterialPreflightGate.isActive()
        );
    }

    void rejectUnsupportedMaterialScenePipeline() {
        MetallumMaterialPreflightGate.rejectMaterialVariant(
                "unsupported scene pipeline role " + this.info.getLocation()
        );
    }

    static boolean shouldSuppressUnsupportedMaterialDraw(
            final boolean materialGenerationActive,
            final boolean sceneColorAttachment,
            final boolean displaySdrAttachment,
            final HdrPipelinePolicy.Role role,
            final boolean materialFlavorAvailable,
            final boolean materialCoverageActive
    ) {
        return materialGenerationActive
                && sceneColorAttachment
                && !displaySdrAttachment
                && (!materialCoverageActive
                || !role.supportsSceneLinearFlavor()
                || !materialFlavorAvailable);
    }

    private static MTLVertexDescriptor buildVertexDescriptor(
            final RenderPipeline pipeline,
            final int firstMetalVertexBufferSlot
    ) {
        VertexFormat[] bindings = pipeline.getVertexFormatBindings();
        MTLVertexDescriptor vertexDesc = new MTLVertexDescriptor();
        long attrIndex = 0;

        for (int i = 0; i < bindings.length; i++) {
            VertexFormat binding = bindings[i];
            if (binding == null || binding.getElements().isEmpty()) {
                continue;
            }

            int metalSlot = firstMetalVertexBufferSlot + i;

            long stride = binding.getVertexSize();
            long stepRate = binding.getStepRate();
            MTLVertexStepFunction stepFunction = stepRate > 0 ? MTLVertexStepFunction.PerInstance : MTLVertexStepFunction.PerVertex;
            vertexDesc.setLayout(metalSlot, stride, stepFunction, stepRate > 0 ? stepRate : 1);

            for (VertexFormatElement element : binding.getElements()) {
                MTLVertexFormat format = MTLVertexFormat.from(element.format());
                if (format == MTLVertexFormat.Invalid) {
                    throw new IllegalStateException("Unsupported vertex attribute format: " + element.format());
                }
                vertexDesc.setAttribute(attrIndex, format.value, element.offset(), metalSlot);
                attrIndex++;
            }
        }

        return vertexDesc;
    }

    static int firstAvailableVertexBufferSlot(final List<ResourceBinding> resources) {
        int maxVertexBufferBinding = -1;
        for (ResourceBinding resource : resources) {
            if (resource.kind() == ResourceKind.UNIFORM_BUFFER && (resource.stageMask() & STAGE_VERTEX) != 0) {
                maxVertexBufferBinding = Math.max(maxVertexBufferBinding, resource.bindingIndex());
            }
        }
        return maxVertexBufferBinding + 1;
    }

    private static void validateSodiumLightSidecarVariants(
            final RenderPipeline pipeline,
            final Map<HdrShaderFlavor, ShaderVariantSource> variants,
            final boolean expectedPatched,
            final int dataBufferSlot
    ) {
        int controlBufferSlot = expectedPatched ? Math.addExact(dataBufferSlot, 1) : -1;
        if (expectedPatched && controlBufferSlot > 30) {
            throw new IllegalStateException(
                    "Sodium light sidecar exceeds Metal vertex buffer slots for pipeline " + pipeline.getLocation()
            );
        }

        String dataBinding = "[[buffer(" + dataBufferSlot + ")]]";
        String controlBinding = "[[buffer(" + controlBufferSlot + ")]]";
        for (Map.Entry<HdrShaderFlavor, ShaderVariantSource> entry : variants.entrySet()) {
            var nativeTerrain = entry.getValue().terrainSpecialization();
            if (nativeTerrain != null) {
                if (entry.getKey() == HdrShaderFlavor.SUN_SHADOW) continue;
                if (nativeTerrain.usesLightSidecar() != expectedPatched
                        || (expectedPatched && (dataBufferSlot != 21 || controlBufferSlot != 22))) {
                    throw new IllegalStateException("Native terrain light sidecar layout changed for " + pipeline.getLocation());
                }
                continue;
            }
            String vertexMsl = entry.getValue().vertexMsl();
            boolean patched = SodiumLightSidecarMslPatcher.isPatched(vertexMsl);
            if (patched != expectedPatched) {
                throw new IllegalStateException(
                        "Sodium light sidecar variants were not patched atomically for pipeline "
                                + pipeline.getLocation()
                );
            }
            if (expectedPatched
                    && (!vertexMsl.contains(dataBinding) || !vertexMsl.contains(controlBinding))) {
                throw new IllegalStateException(
                        "Sodium light sidecar buffer slots changed for pipeline " + pipeline.getLocation()
                                + " flavor " + entry.getKey()
                );
            }
        }
    }

    @Override
    public synchronized void close() {
        if (this.closed) {
            com.metallum.Metallum.LOGGER.debug(
                    "Pipeline close ignored (already closed): name={}",
                    this.info.getLocation()
            );
            return;
        }

        com.metallum.Metallum.LOGGER.debug(
                "Pipeline close start: name={}",
                this.info.getLocation()
        );

        this.closed = true;

        // Snapshot handles to release and clear map immediately
        List<OwnedPipelineHandle> handlesToRelease = new java.util.ArrayList<>(this.pipelines.values());
        this.pipelines.clear();
        this.deferredShaders.clear();

        for (OwnedPipelineHandle owned : handlesToRelease) {
            if (owned != null) {
                owned.release();
            }
        }

        com.metallum.Metallum.LOGGER.debug(
                "Pipeline close end: name={}",
                this.info.getLocation()
        );
    }

    private static final class OwnedPipelineHandle {
        final MemorySegment handle;
        private final String pipelineName;
        private final int compilationId;
        private boolean released = false;

        OwnedPipelineHandle(MemorySegment handle, String pipelineName, int compilationId) {
            this.handle = handle;
            this.pipelineName = pipelineName;
            this.compilationId = compilationId;
        }

        synchronized void release() {
            if (this.released) {
                com.metallum.Metallum.LOGGER.warn(
                        "Pipeline duplicate release attempted: name={}, compilationId={}, handle=0x{}",
                        this.pipelineName, this.compilationId, Long.toHexString(this.handle.address())
                );
                return;
            }
            this.released = true;
            com.metallum.Metallum.LOGGER.debug(
                    "Pipeline release: name={}, compilationId={}, releasing=0x{}",
                    this.pipelineName, this.compilationId, Long.toHexString(this.handle.address())
            );
            MetalNativeBridge.metallum_release_object(this.handle);
        }
    }
}
