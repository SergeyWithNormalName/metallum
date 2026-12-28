package com.metallum.client.metal.render;

import com.metallum.client.lighting.cloud.CloudAppearanceShader;
import com.metallum.client.lighting.water.WaterStarReflection;

import com.metallum.client.hdr.HdrPipelinePolicy;
import com.metallum.client.hdr.HdrShaderFlavor;
import com.metallum.client.hdr.MetallumMaterialPreflightGate;
import com.metallum.client.hdr.SceneLinearPreflightGate;
import com.metallum.client.gi.receiver.GiReceiverBindingAbi;
import com.metallum.client.gi.receiver.GiReceiverLayout;
import com.metallum.client.gi.receiver.GiReceiverRuntime;
import com.metallum.client.gi.live.GiLiveRuntime;
import com.metallum.client.lighting.reflection.VertexReflectionBindingAbi;
import com.metallum.client.lighting.reflection.VertexReflectionExperiment;
import com.metallum.client.lighting.shader.AdvancedDirectLightingShaderPatcher;
import com.metallum.client.lighting.shader.SparseSolidEraseShaderPatcher;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionDynamicModels;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime;
import com.metallum.client.lighting.shader.AdvancedLightingBindingAbi;
import com.metallum.client.lighting.shader.AdvancedLightingPreflightGate;
import com.metallum.client.lighting.shader.CloudShadowBindingAbi;
import com.metallum.client.lighting.shader.EnvironmentShadowBindingAbi;
import com.metallum.client.lighting.shader.PlanarReflectionBindingAbi;
import com.metallum.client.lighting.shader.L6TemporalShaderPatcher;
import com.metallum.client.lighting.shader.GlassOpticsShader;
import com.metallum.client.lighting.shader.L6TemporalShadowExperiment;
import com.metallum.client.lighting.shader.VoxelShadowBindingAbi;
import com.metallum.client.compat.sodium.SodiumLightSidecar;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.BindGroupLayout.UniformDescription;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.ShaderSource;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.mojang.blaze3d.vulkan.VulkanBindGroupLayout;
import com.mojang.blaze3d.vulkan.VulkanBindGroupLayout.VulkanBindGroupEntryType;
import com.mojang.blaze3d.vulkan.glsl.*;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.util.spvc.Spv;
import org.lwjgl.util.spvc.Spvc;
import org.lwjgl.util.spvc.SpvcMslShaderInterfaceVar2;
import org.lwjgl.util.spvc.SpvcReflectedResource;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Environment(EnvType.CLIENT)
final class MetalCrossShaderCompiler {
    private static final Set<String> BUILT_IN_UNIFORMS = Set.of("Projection", "Lighting", "Fog", "Globals");
    private static final int MSL_VERSION_4_0 = 0x040000;
    private static final Pattern VERTEX_ENTRY_PATTERN = Pattern.compile("\\bvertex\\s+\\w+\\s+(\\w+)\\s*\\(");
    private static final Pattern FRAGMENT_ENTRY_PATTERN = Pattern.compile("\\bfragment\\s+\\w+\\s+(\\w+)\\s*\\(");
    private static final Map<String, Integer> L8_REACTIVE_OUTPUT_LOCATIONS = Map.of(
            "fragColor", 0,
            "metallumL8ReactiveMask", 1
    );
    private static final Map<String, Integer> L6_TEMPORAL_OUTPUT_LOCATIONS = Map.of(
            "fragColor", 0,
            L6TemporalShaderPatcher.HISTORY_OUTPUT, 1
    );
    private static final Map<String, Integer> SPARSE_SOLID_MISS_OUTPUT_LOCATIONS = Map.of(
            "metallumSparseMissPosition", 2,
            "metallumSparseMissNormal", 3,
            "metallumSparseMissAlbedo", 4,
            "metallumSparseMissDepthTransmittance", 5
    );
    private static final String VOXEL_TRAVERSAL_LOOP_MSL =
            "    for (uint hardStep = 0u; hardStep < maxSteps; hardStep++)";
    private static final String VOXEL_TRAVERSAL_LOOP_NO_UNROLL_MSL =
            "    #pragma clang loop unroll(disable)\n" + VOXEL_TRAVERSAL_LOOP_MSL;

    private MetalCrossShaderCompiler() {
    }

    static MetalCompiledRenderPipeline compile(final MetalDevice device, final RenderPipeline pipeline, final ShaderSource shaderSource) {
        try {
            HdrPipelinePolicy.Role role = classifyPipeline(pipeline);
            var nativeTerrain = compileNativeTerrain(device, pipeline, shaderSource, role);
            if (nativeTerrain != null) return nativeTerrain;
            if (SparseSolidMissCapture.TILED && SparseSolidMissCapture.requested(pipeline)) {
                // The ordinary GLSL gather has a fourth target and a different payload.
                throw new IllegalStateException("Tile lighting requires the native terrain shader");
            }
            EnumMap<HdrShaderFlavor, MetalCompiledRenderPipeline.ShaderVariantSource> variants =
                    new EnumMap<>(HdrShaderFlavor.class);

            MetalCompiledRenderPipeline.ShaderVariantSource legacy = compileVariant(
                    device,
                    pipeline,
                    shaderSource,
                    HdrShaderFlavor.LEGACY
            );
            variants.put(HdrShaderFlavor.LEGACY, legacy);
            if (WaterReducedReflectionRenderer.isHiZReceiverPipeline(pipeline) || HalfDiffuseRenderer.isCapture(pipeline)) {
                // Depth and normal data have no scene-linear or reactive color attachment.
                // Reuse the canonical Sodium binding indices even after unused stages disappear.
                var receiver = compileVariant(device, pipeline, shaderSource,
                        HdrShaderFlavor.METALLUM_ADVANCED, legacy.resources());
                validateUtilityVariantLayout(pipeline, legacy, receiver);
                variants.put(HdrShaderFlavor.METALLUM_ADVANCED, receiver);
                return new MetalCompiledRenderPipeline(device, pipeline, HdrPipelinePolicy.Role.UNKNOWN, variants);
            }


            if (HalfDiffuseRenderer.isConsumer(pipeline)) {
                var basic = compileVariant(device,pipeline,shaderSource,HdrShaderFlavor.METALLUM_ADVANCED,legacy.resources());
                var reactive = compileVariant(device,pipeline,shaderSource,HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE,legacy.resources());
                validateVariantParity(device,pipeline,HdrShaderFlavor.METALLUM_ADVANCED,legacy,basic);
                validateVariantParity(device,pipeline,HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE,legacy,reactive);
                variants.put(HdrShaderFlavor.METALLUM_ADVANCED,basic);
                variants.put(HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE,reactive);
                return new MetalCompiledRenderPipeline(device,pipeline,role,variants);
            }

            if (com.metallum.client.hdr.HdrSemanticState.isRequested()
                    && role == HdrPipelinePolicy.Role.SCENE_RASTER) {
                try {
                    MetalCompiledRenderPipeline.ShaderVariantSource semantic = compileVariant(
                            device,
                            pipeline,
                            shaderSource,
                            HdrShaderFlavor.LEGACY_HDR_SEMANTIC
                    );
                    validateVariantParity(
                            device, pipeline, HdrShaderFlavor.LEGACY_HDR_SEMANTIC, legacy, semantic
                    );
                    variants.put(HdrShaderFlavor.LEGACY_HDR_SEMANTIC, semantic);
                } catch (ShaderCompileException | RuntimeException exception) {
                    com.metallum.Metallum.LOGGER.warn(
                            "Legacy HDR semantic variant is unavailable for {}; output remains on the base Legacy shader: {}",
                            pipeline.getLocation(),
                            failureMessage(exception)
                    );
                }
            }

            if (SceneLinearPreflightGate.shouldCompileSceneVariants() && role.supportsSceneLinearFlavor()) {
                HdrShaderFlavor sceneFlavor = role.sceneLinearFlavor();
                try {
                    MetalCompiledRenderPipeline.ShaderVariantSource sceneLinear = compileVariant(
                            device,
                            pipeline,
                            shaderSource,
                            sceneFlavor
                    );
                    validateVariantParity(device, pipeline, sceneFlavor, legacy, sceneLinear);
                    variants.put(sceneFlavor, sceneLinear);
                } catch (ShaderCompileException | RuntimeException exception) {
                    SceneLinearPreflightGate.rejectSceneVariant(
                            "failed to compile " + sceneFlavor + " for " + pipeline.getLocation()
                                    + ": " + failureMessage(exception)
                    );
                }
            }

            if (MetallumMaterialPreflightGate.shouldCompileMaterialVariants()) {
                if (role.supportsSceneLinearFlavor()) {
                    try {
                        MetalCompiledRenderPipeline.ShaderVariantSource material = compileVariant(
                                device,
                                pipeline,
                                shaderSource,
                                HdrShaderFlavor.METALLUM
                        );
                        validateVariantParity(device, pipeline, HdrShaderFlavor.METALLUM, legacy, material);
                        variants.put(HdrShaderFlavor.METALLUM, material);
                    } catch (ShaderCompileException | RuntimeException exception) {
                        MetallumMaterialPreflightGate.rejectMaterialVariant(
                                "failed to compile METALLUM for " + pipeline.getLocation()
                                        + ": " + failureMessage(exception)
                        );
                    }
                }
            }

            if (AdvancedLightingPreflightGate.shouldCompileAdvancedVariants()
                    && isAdvancedLightingReceiverPipeline(pipeline)) {
                try {
                    MetalCompiledRenderPipeline.ShaderVariantSource advanced = compileVariant(
                            device,
                            pipeline,
                            shaderSource,
                            HdrShaderFlavor.METALLUM_ADVANCED
                    );
                    validateVariantParity(
                            device, pipeline,
                            HdrShaderFlavor.METALLUM_ADVANCED,
                            legacy,
                            advanced
                    );
                    variants.put(HdrShaderFlavor.METALLUM_ADVANCED, advanced);
                    if (isSodiumTerrainReceiverPipeline(pipeline)) {
                        try {
                            var zeroSky = compileVariant(device, pipeline, shaderSource,
                                    HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY);
                            validateVariantParity(device, pipeline, HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY, legacy, zeroSky);
                            variants.put(HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY, zeroSky);
                        } catch (ShaderCompileException | RuntimeException exception) {
                            com.metallum.Metallum.LOGGER.warn("Failed to compile zero-sky terrain variant for {}: {}",
                                    pipeline.getLocation(), failureMessage(exception));
                        }
                        try {
                            MetalCompiledRenderPipeline.ShaderVariantSource ambient = compileVariant(
                                    device,
                                    pipeline,
                                    shaderSource,
                                    HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY
                            );
                            validateVariantParity(
                                    device, pipeline,
                                    HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY,
                                    legacy,
                                    ambient
                            );
                            variants.put(HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY, ambient);
                        } catch (ShaderCompileException | RuntimeException exception) {
                            com.metallum.Metallum.LOGGER.warn(
                                    "Failed to compile METALLUM_ADVANCED_AMBIENT_ONLY variant for {}: {}",
                                    pipeline.getLocation(),
                                    failureMessage(exception)
                            );
                        }

                        MetalCompiledRenderPipeline.ShaderVariantSource reactive = compileVariant(
                                device,
                                pipeline,
                                shaderSource,
                                HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE
                        );
                        validateVariantParity(
                                device, pipeline,
                                HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE,
                                legacy,
                                reactive
                        );
                        variants.put(HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE, reactive);

                        if (L6TemporalShadowExperiment.enabled()
                                && isSodiumOpaqueTerrainReceiverPipeline(pipeline)) {
                            try {
                                MetalCompiledRenderPipeline.ShaderVariantSource temporal = compileVariant(
                                        device,
                                        pipeline,
                                        shaderSource,
                                        HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL
                                );
                                validateVariantParity(
                                        device, pipeline,
                                        HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL,
                                        legacy,
                                        temporal
                                );
                                variants.put(HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL, temporal);
                            } catch (ShaderCompileException | RuntimeException exception) {
                                AdvancedLightingPreflightGate.rejectAdvancedVariant(
                                        "failed to compile METALLUM_ADVANCED_L6_TEMPORAL for "
                                                + pipeline.getLocation() + ": "
                                                + failureMessage(exception)
                                );
                            }
                        }

                        try {
                            MetalCompiledRenderPipeline.ShaderVariantSource reactiveAmbient = compileVariant(
                                    device,
                                    pipeline,
                                    shaderSource,
                                    HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY
                            );
                            validateVariantParity(
                                    device, pipeline,
                                    HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY,
                                    legacy,
                                    reactiveAmbient
                            );
                            variants.put(HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY, reactiveAmbient);
                        } catch (ShaderCompileException | RuntimeException exception) {
                            com.metallum.Metallum.LOGGER.warn(
                                    "Failed to compile METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY variant for {}: {}",
                                    pipeline.getLocation(),
                                    failureMessage(exception)
                            );
                        }
                    }
                } catch (ShaderCompileException | RuntimeException exception) {
                    AdvancedLightingPreflightGate.rejectAdvancedVariant(
                            "failed to compile METALLUM_ADVANCED receiver for "
                                    + pipeline.getLocation()
                                    + ": " + failureMessage(exception)
                    );
                }
            }

            if (AdvancedLightingPreflightGate.shouldCompileAdvancedVariants()
                    && isSunShadowCasterPipeline(pipeline)) {
                try {
                    MetalCompiledRenderPipeline.ShaderVariantSource shadow = compileVariant(
                            device,
                            pipeline,
                            shaderSource,
                            HdrShaderFlavor.SUN_SHADOW,
                            legacy.resources()
                    );
                    validateUtilityVariantLayout(pipeline, legacy, shadow);
                    variants.put(HdrShaderFlavor.SUN_SHADOW, shadow);
                } catch (ShaderCompileException | RuntimeException exception) {
                    AdvancedLightingPreflightGate.rejectAdvancedVariant(
                            "failed to compile L4 shadow caster for "
                                    + pipeline.getLocation()
                                    + ": " + failureMessage(exception)
                    );
                }
            }

            EnumMap<HdrShaderFlavor, MetalCompiledRenderPipeline.ShaderVariantSource> patchedVariants =
                    patchSodiumLightSidecar(device, pipeline, variants);
            if (patchedVariants != null) {
                MetalCompiledRenderPipeline patchedPipeline = null;
                try {
                    patchedPipeline = new MetalCompiledRenderPipeline(device, pipeline, role, patchedVariants);
                    if (patchedPipeline.isValid()) {
                        SodiumLightSidecar.notePatchedPipeline(pipeline.getLocation().toString());
                        return patchedPipeline;
                    }
                    patchedPipeline.close();
                    SodiumLightSidecar.fail(
                            "Metal rejected the patched terrain shader pipeline " + pipeline.getLocation(),
                            null
                    );
                } catch (RuntimeException exception) {
                    if (patchedPipeline != null) {
                        patchedPipeline.close();
                    }
                    SodiumLightSidecar.fail(
                            "Metal could not compile the patched terrain shader pipeline " + pipeline.getLocation(),
                            exception
                    );
                }
            }

            return new MetalCompiledRenderPipeline(device, pipeline, role, variants);
        } catch (ShaderCompileException e) {
            throw new IllegalStateException("Failed to compile Metal cross shader for pipeline " + pipeline.getLocation(), e);
        }
    }

    @Nullable
    private static EnumMap<HdrShaderFlavor, MetalCompiledRenderPipeline.ShaderVariantSource> patchSodiumLightSidecar(
            final MetalDevice device,
            final RenderPipeline pipeline,
            final EnumMap<HdrShaderFlavor, MetalCompiledRenderPipeline.ShaderVariantSource> variants
    ) {
        if (!SodiumLightSidecar.isRuntimeActive() || !SodiumLightSidecarMslPatcher.isTarget(pipeline)) {
            return null;
        }

        MetalCompiledRenderPipeline.ShaderVariantSource legacy = variants.get(HdrShaderFlavor.LEGACY);
        if (legacy == null) {
            SodiumLightSidecar.fail(
                    "target terrain pipeline is missing its legacy shader flavor " + pipeline.getLocation(),
                    null
            );
            return null;
        }

        try {
            device.sodiumLightSidecarBindings();
            int dataBufferSlot = Math.addExact(
                    MetalCompiledRenderPipeline.firstAvailableVertexBufferSlot(legacy.resources()),
                    MetalRenderPass.MAX_VERTEX_BUFFERS
            );
            int controlBufferSlot = Math.addExact(dataBufferSlot, 1);
            EnumMap<HdrShaderFlavor, MetalCompiledRenderPipeline.ShaderVariantSource> patchedVariants =
                    new EnumMap<>(HdrShaderFlavor.class);

            for (Map.Entry<HdrShaderFlavor, MetalCompiledRenderPipeline.ShaderVariantSource> entry
                    : variants.entrySet()) {
                MetalCompiledRenderPipeline.ShaderVariantSource variant = entry.getValue();
                if (variant.terrainSpecialization() != null) {
                    patchedVariants.put(entry.getKey(), variant);
                    continue;
                }
                SodiumLightSidecarMslPatcher.Result patch = SodiumLightSidecarMslPatcher.patch(
                        variant.vertexMsl(),
                        variant.vertexEntryPoint(),
                        dataBufferSlot,
                        controlBufferSlot
                );
                if (!patch.success()) {
                    com.metallum.Metallum.LOGGER.warn(
                            "Sodium light sidecar did not patch pipeline {} flavor {}; keeping legacy packed lighting: {}",
                            pipeline.getLocation(),
                            entry.getKey(),
                            patch.reason()
                    );
                    SodiumLightSidecar.fail(
                            "could not patch terrain pipeline " + pipeline.getLocation()
                                    + " flavor " + entry.getKey() + ": " + patch.reason(),
                            null
                    );
                    return null;
                }
                patchedVariants.put(entry.getKey(), new MetalCompiledRenderPipeline.ShaderVariantSource(
                        patch.source(),
                        variant.fragmentMsl(),
                        variant.vertexEntryPoint(),
                        variant.fragmentEntryPoint(),
                        variant.resources(),
                        variant.semanticOutput()
                ));
            }

            return patchedVariants;
        } catch (RuntimeException exception) {
            com.metallum.Metallum.LOGGER.warn(
                    "Sodium light sidecar could not prepare pipeline {}; keeping legacy packed lighting",
                    pipeline.getLocation(),
                    exception
            );
            SodiumLightSidecar.fail(
                    "could not prepare terrain shader sidecar slots for pipeline " + pipeline.getLocation(),
                    exception
            );
            return null;
        }
    }

    // Standard Advanced terrain owns the fixed Sodium resource ABI. Utility passes
    // select Advanced unconditionally, and ordinary passes load other contracts on use.
    @Nullable
    private static MetalCompiledRenderPipeline compileNativeTerrain(
            final MetalDevice device, final RenderPipeline pipeline, final ShaderSource shaderSource,
            final HdrPipelinePolicy.Role role
    ) {
        if (!NativeTerrainRaster.supportsCompleteRaster()
                || !AdvancedLightingPreflightGate.shouldCompileAdvancedVariants()
                || !NativeTerrainRaster.isNativeTerrainPipeline(pipeline)
                || (isSodiumReflectionTerrainPipeline(pipeline) && SodiumLightSidecar.isConfigured())) {
            return null;
        }
        var advanced = NativeTerrainRaster.probe(device, pipeline, HdrShaderFlavor.METALLUM_ADVANCED);
        if (advanced == null || !matchesNativeTerrainLayout(pipeline, advanced.resources())) return null;

        var eager = new EnumMap<HdrShaderFlavor, MetalCompiledRenderPipeline.ShaderVariantSource>(HdrShaderFlavor.class);
        eager.put(HdrShaderFlavor.METALLUM_ADVANCED, advanced);
        if (WaterReducedReflectionRenderer.isHiZReceiverPipeline(pipeline) || HalfDiffuseRenderer.isCapture(pipeline)) {
            return new MetalCompiledRenderPipeline(device, pipeline, HdrPipelinePolicy.Role.UNKNOWN, eager);
        }

        var reactive = NativeTerrainRaster.probe(device, pipeline, HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE);
        if (reactive == null || !role.supportsSceneLinearFlavor()) return null;
        validateVariantParity(device, pipeline, HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE, advanced, reactive);
        eager.put(HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE, reactive);
        if (HalfDiffuseRenderer.isConsumer(pipeline)) {
            return new MetalCompiledRenderPipeline(device, pipeline, role, eager);
        }

        var deferred = new EnumMap<HdrShaderFlavor, MetalCompiledRenderPipeline.DeferredShader>(HdrShaderFlavor.class);
        deferred.put(HdrShaderFlavor.LEGACY, deferredTerrainShader(device, pipeline, shaderSource, advanced,
                HdrShaderFlavor.LEGACY));
        if (com.metallum.client.hdr.HdrSemanticState.isRequested() && role == HdrPipelinePolicy.Role.SCENE_RASTER) {
            deferred.put(HdrShaderFlavor.LEGACY_HDR_SEMANTIC, deferredTerrainShader(device, pipeline, shaderSource,
                    advanced, HdrShaderFlavor.LEGACY_HDR_SEMANTIC));
        }
        if (SceneLinearPreflightGate.shouldCompileSceneVariants()) {
            var flavor = role.sceneLinearFlavor();
            deferred.put(flavor, deferredTerrainShader(device, pipeline, shaderSource, advanced, flavor));
        }
        if (MetallumMaterialPreflightGate.shouldCompileMaterialVariants()) {
            deferred.put(HdrShaderFlavor.METALLUM, deferredTerrainShader(device, pipeline, shaderSource, advanced,
                    HdrShaderFlavor.METALLUM));
        }
        for (var flavor : List.of(HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY,
                HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY,
                HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY)) {
            var nativeVariant = NativeTerrainRaster.probe(device, pipeline, flavor);
            if (nativeVariant != null) {
                validateVariantParity(device, pipeline, flavor, advanced, nativeVariant);
                eager.put(flavor, nativeVariant);
            } else if (flavor != HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY) {
                // Zero-sky is a lookup-only fast path. When it has no native shader,
                // getPrewarmedZeroSkyPipeline keeps using the full Advanced shader.
                deferred.put(flavor, deferredTerrainShader(device, pipeline, shaderSource, advanced, flavor));
            }
        }
        if (isSunShadowCasterPipeline(pipeline)) {
            var shadow = NativeTerrainRaster.probe(device, pipeline, HdrShaderFlavor.SUN_SHADOW);
            if (shadow != null) {
                validateUtilityVariantLayout(pipeline, advanced, shadow);
                eager.put(HdrShaderFlavor.SUN_SHADOW, shadow);
            } else {
                deferred.put(HdrShaderFlavor.SUN_SHADOW, deferredTerrainShader(device, pipeline, shaderSource,
                        advanced, HdrShaderFlavor.SUN_SHADOW));
            }
        }
        var compiled = new MetalCompiledRenderPipeline(device, pipeline, role, eager, deferred);
        if (compiled.isValid() && SodiumNativePreflight.isActive()) {
            com.metallum.Metallum.LOGGER.info(
                    "METALLUM_NATIVE_TERRAIN_PREFLIGHT pipeline={} eager_native={} deferred_glsl={}",
                    pipeline.getLocation(), eager.keySet(), deferred.keySet());
        }
        return compiled;
    }

    private static MetalCompiledRenderPipeline.DeferredShader deferredTerrainShader(
            final MetalDevice device, final RenderPipeline pipeline, final ShaderSource shaderSource,
            final MetalCompiledRenderPipeline.ShaderVariantSource canonical, final HdrShaderFlavor flavor
    ) {
        return () -> {
            var shader = compileVariant(device, pipeline, shaderSource, flavor, canonical.resources());
            if (flavor == HdrShaderFlavor.SUN_SHADOW) {
                validateUtilityVariantLayout(pipeline, canonical, shader);
            } else {
                validateVariantParity(device, pipeline, flavor, canonical, shader);
            }
            return shader;
        };
    }

    private static boolean matchesNativeTerrainLayout(
            final RenderPipeline pipeline, final List<MetalCompiledRenderPipeline.ResourceBinding> bindings
    ) {
        var layouts = pipeline.getBindGroupLayouts();
        var uniforms = BindGroupLayout.flattenUniforms(layouts);
        var samplers = BindGroupLayout.flattenSamplers(layouts);
        int pushConstants = bindings.stream().anyMatch(binding -> binding.name().equals("push_constants")) ? 1 : 0;
        if (uniforms.size() + samplers.size() != bindings.size() - pushConstants) return false;
        for (var binding : bindings) {
            switch (binding.kind()) {
                case UNIFORM_BUFFER -> {
                    if (binding.name().equals("push_constants")) continue;
                    var uniform = findUniform(uniforms, binding.name());
                    if (uniform == null || uniform.gpuFormat() != null) return false;
                }
                case SAMPLED_IMAGE -> {
                    if (!samplers.contains(binding.name())) return false;
                }
                case TEXEL_BUFFER -> {
                    var uniform = findUniform(uniforms, binding.name());
                    if (uniform == null || !Objects.equals(uniform.gpuFormat(), binding.texelBufferFormat())) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static String failureMessage(final Exception exception) {
        String message = exception.getMessage();
        return message == null || message.isBlank()
                ? exception.getClass().getSimpleName()
                : message;
    }

    private static MetalCompiledRenderPipeline.ShaderVariantSource compileVariant(
            final MetalDevice device,
            final RenderPipeline pipeline,
            final ShaderSource shaderSource,
            final HdrShaderFlavor flavor
    ) throws ShaderCompileException {
        return compileVariant(device, pipeline, shaderSource, flavor, null);
    }

    private static MetalCompiledRenderPipeline.ShaderVariantSource compileVariant(
            final MetalDevice device,
            final RenderPipeline pipeline,
            final ShaderSource shaderSource,
            final HdrShaderFlavor flavor,
            @Nullable final List<MetalCompiledRenderPipeline.ResourceBinding> canonicalResources
    ) throws ShaderCompileException {
        return compileVariant(device,pipeline,shaderSource,flavor,canonicalResources,false);
    }

    /** Separate opt-in source/cache entry. It never replaces the ordinary compiled variant. */
    static MetalCompiledRenderPipeline.ShaderVariantSource compileSignedMetalLabVariant(
            final MetalDevice device, final RenderPipeline pipeline, final ShaderSource shaderSource,
            final HdrShaderFlavor flavor, final List<MetalCompiledRenderPipeline.ResourceBinding> canonicalResources
    ) throws ShaderCompileException {
        if (!com.metallum.client.metal.render.bridge.SignedMetalLabNative.requested()
                || flavor == HdrShaderFlavor.SUN_SHADOW) {
            throw new ShaderCompileException("Signed metal lab variant refused");
        }
        var variant = compileVariant(device,pipeline,shaderSource,flavor,canonicalResources,true);
        if (!SodiumLightSidecar.isRuntimeActive() || !SodiumLightSidecarMslPatcher.isTarget(pipeline)) return variant;
        // Ordinary preflight patches this same vertex module outside named descriptors. The lab
        // fragment may not silently replace that vertex function or fail identity solely because
        // its deterministic external sidecar patch was omitted.
        device.sodiumLightSidecarBindings();
        int dataSlot = Math.addExact(MetalCompiledRenderPipeline.firstAvailableVertexBufferSlot(canonicalResources),
                MetalRenderPass.MAX_VERTEX_BUFFERS);
        var patch = SodiumLightSidecarMslPatcher.patch(variant.vertexMsl(), variant.vertexEntryPoint(),
                dataSlot, Math.addExact(dataSlot, 1));
        if (!patch.success()) throw new ShaderCompileException("Signed metal lab sidecar vertex patch failed: " + patch.reason());
        return new MetalCompiledRenderPipeline.ShaderVariantSource(patch.source(), variant.fragmentMsl(),
                variant.vertexEntryPoint(), variant.fragmentEntryPoint(), variant.resources(),
                variant.semanticOutput(), variant.signedMetalLabWriterKind());
    }

    private static MetalCompiledRenderPipeline.ShaderVariantSource compileVariant(
            final MetalDevice device, final RenderPipeline pipeline, final ShaderSource shaderSource,
            final HdrShaderFlavor flavor,
            @Nullable final List<MetalCompiledRenderPipeline.ResourceBinding> canonicalResources,
            final boolean signedMetalLab
    ) throws ShaderCompileException {
        if (!signedMetalLab) {
            var nativeVariant = NativeTerrainRaster.probe(device, pipeline, flavor);
            if (nativeVariant != null) return nativeVariant;
        }
        boolean vertexReflection = VertexReflectionExperiment.isLayoutEnabled()
                && isSodiumReflectionTerrainPipeline(pipeline)
                && isAdvancedFlavor(flavor);
        ShaderDefines vertexDefines = vertexReflection
                ? withVertexReflectionDefine(pipeline.getShaderDefines())
                : pipeline.getShaderDefines();
        ShaderDefines fragmentDefines = vertexDefines;
        boolean nonWaterTerrain = isSodiumReflectionTerrainPipeline(pipeline)
                && !"pipeline/translucent_terrain".equals(pipeline.getLocation().getPath())
                && isAdvancedFlavor(flavor);
        if (nonWaterTerrain) {
            var builder = ShaderDefines.builder();
            for (String flag : fragmentDefines.flags()) builder.define(flag);
            for (var value : fragmentDefines.values().entrySet()) builder.define(value.getKey(), value.getValue());
            fragmentDefines = builder.define("METALLUM_NON_WATER_TERRAIN_V1", 1).build();
        }
        boolean glassOptics = !signedMetalLab && isAdvancedFlavor(flavor)
                && !com.metallum.client.metal.render.bridge.SignedMetalLabNative.requested()
                && isSodiumReflectionTerrainPipeline(pipeline)
                && "pipeline/translucent_terrain".equals(pipeline.getLocation().getPath())
                && MetalCompiledRenderPipeline.usesStraightAlphaBlend(pipeline);
        if (glassOptics) {
            var builder = ShaderDefines.builder();
            for (String flag : fragmentDefines.flags()) builder.define(flag);
            for (var value : fragmentDefines.values().entrySet()) builder.define(value.getKey(), value.getValue());
            fragmentDefines = builder.define(GlassOpticsShader.DEFINE).build();
        }
        if ((HalfDiffuseRenderer.isCapture(pipeline) || HalfDiffuseRenderer.isConsumer(pipeline)) && isAdvancedFlavor(flavor)) {
            var builder = ShaderDefines.builder();
            for (String flag : fragmentDefines.flags()) builder.define(flag);
            for (var value : fragmentDefines.values().entrySet()) builder.define(value.getKey(), value.getValue());
            fragmentDefines = builder.define("METALLUM_HALF_DIFFUSE_PASS_V1", 1).build();
        }
        if (signedMetalLab) {
            var builder = ShaderDefines.builder();
            for (String flag : fragmentDefines.flags()) builder.define(flag);
            for (var value : fragmentDefines.values().entrySet()) builder.define(value.getKey(),value.getValue());
            builder.define(SignedMetalLabOutputs.DEFINE,1);
            if (SignedMetalLabOutputs.requiresZeroOnly(pipeline)) {
                // Postblend delta requires destination provenance. Blended/masked writers only
                // erase eligibility, even when their Geometry material happens to be metallic.
                builder.define(SignedMetalLabOutputs.ZERO_ONLY_DEFINE,1);
            }
            fragmentDefines = builder.build();
        }
        IntermediaryShaderModule vertexSpirv;
        IntermediaryShaderModule fragmentSpirv;
        if (!signedMetalLab && SodiumPreflightShaderCompiler.isActive()) {
            MetalDevice.ShaderModulePair pair = device.getOrCompileShaderPair(
                    pipeline.getVertexShader(), vertexDefines,
                    pipeline.getFragmentShader(), fragmentDefines,
                    shaderSource, flavor);
            vertexSpirv = pair.vertex();
            fragmentSpirv = pair.fragment();
        } else {
            vertexSpirv = device.getOrCompileShader(
                    pipeline.getVertexShader(), ShaderType.VERTEX, vertexDefines, shaderSource, flavor);
            fragmentSpirv = device.getOrCompileShader(
                    pipeline.getFragmentShader(), ShaderType.FRAGMENT, fragmentDefines, shaderSource, flavor);
        }
        if (vertexSpirv == IntermediaryShaderModule.INVALID || fragmentSpirv == IntermediaryShaderModule.INVALID) {
            throw new IllegalStateException(
                    "Couldn't compile " + flavor + " shader for pipeline " + pipeline.getLocation()
            );
        }
        IntermediaryShaderModule vertexLayoutSpirv = withoutExternalVertexReflectionSamplers(
                vertexSpirv,
                flavor
        );
        IntermediaryShaderModule fragmentLayoutSpirv = withoutExternalShadowSamplers(
                fragmentSpirv,
                flavor,
                nonWaterTerrain
        );
        fragmentLayoutSpirv = withoutExternalL6TemporalResources(fragmentLayoutSpirv, flavor);
        fragmentLayoutSpirv = withoutCloudContactDepth(fragmentLayoutSpirv);
        if (vertexSpirv.outputs().stream().anyMatch(output -> CloudAppearanceShader.EDGE_VARYING.equals(output.name()))
                != fragmentSpirv.inputs().stream().anyMatch(input -> CloudAppearanceShader.EDGE_VARYING.equals(input.name()))) {
            throw new ShaderCompileException("Material cloud shaders require matching vertex and fragment layouts");
        }
        // Fragment chest atlas is borrowed/external too; it must never enter Mojang's named pipeline descriptors.
        fragmentLayoutSpirv = withoutExternalVertexReflectionSamplers(fragmentLayoutSpirv, flavor);

        List<VulkanBindGroupLayout.Entry> layoutEntries = new ArrayList<>();
        if (canonicalResources != null) {
            seedCanonicalLayout(layoutEntries, canonicalResources);
        }
        addToBindGroup(layoutEntries, vertexLayoutSpirv, pipeline);
        addToBindGroup(layoutEntries, fragmentLayoutSpirv, pipeline);
        canonicalizeLayoutEntries(layoutEntries);
        List<String> vertexOutputs = extractVariableNames(vertexSpirv.outputs());

        vertexLayoutSpirv.rebind(
                tolerateUnprovidedInputs(MetalPipelineSupport.vertexAttributeNames(pipeline), vertexLayoutSpirv.inputs()),
                layoutEntries
        );
        var nativeBindings = canonicalResources != null && NativeTerrainRaster.isVanillaTerrain(pipeline)
                ? canonicalResources : List.<MetalCompiledRenderPipeline.ResourceBinding>of();
        MslShader vertexMsl = spirvToMsl(
                vertexSpirv.spirv(),
                layoutEntries.size(),
                vertexAttributeFormats(pipeline), Map.of(), nativeBindings
        );

        fragmentLayoutSpirv.rebind(
                tolerateUnprovidedInputs(vertexOutputs, fragmentLayoutSpirv.inputs()),
                layoutEntries
        );
        boolean reactive = flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY;
        boolean temporal = flavor == HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL;
        Map<String, Integer> outputLocations = reactive ? L8_REACTIVE_OUTPUT_LOCATIONS
                : temporal ? L6_TEMPORAL_OUTPUT_LOCATIONS : Map.of();
        boolean sparseSolidMiss = isAdvancedFlavor(flavor) && HalfDiffuseRenderer.isConsumer(pipeline)
                && fragmentDefines.flags().contains(SparseSolidMissCapture.DEFINE);
        boolean sparseErase = isAdvancedFlavor(flavor) && SparseSolidMissCapture.erase(pipeline);
        if (sparseSolidMiss || sparseErase) {
            outputLocations = new HashMap<>(outputLocations);
            outputLocations.put("fragColor", 0);
            if (sparseSolidMiss) {
                outputLocations.putAll(SPARSE_SOLID_MISS_OUTPUT_LOCATIONS);
            } else {
                outputLocations.put(SparseSolidEraseShaderPatcher.OUTPUT, 2);
            }
        }
        if (glassOptics) {
            outputLocations = new HashMap<>(outputLocations);
            outputLocations.put("fragColor", 0);
            outputLocations.put(GlassOpticsShader.TRANSMISSION_OUTPUT, GlassOpticsShader.INTERMEDIATE_LOCATION);
        }
        MslShader fragmentMsl = spirvToMsl(
                fragmentSpirv.spirv(),
                layoutEntries.size(),
                Map.of(),
                SignedMetalLabOutputs.locations(extractVariableNames(fragmentSpirv.outputs()), outputLocations),
                nativeBindings
        );

        String fragmentSource = isAdvancedFlavor(flavor)
                ? preserveVoxelShadowTraversalLoop(fragmentMsl.source())
                : fragmentMsl.source();
        if (fragmentSource.contains(com.metallum.client.lighting.reflection.geometry.GeometryReflectionEntityTextureArray.GLSL_SAMPLER)) {
            fragmentSource = com.metallum.client.lighting.reflection.geometry.GeometryReflectionEntityTextureArray
                    .rebindExternalSampler(fragmentSource);
        }
        if (WaterReducedReflectionRenderer.leanCaptureRequested()
                && WaterReducedReflectionRenderer.isGeometryCapturePipeline(pipeline)
                && isAdvancedFlavor(flavor)) {
            fragmentSource = specializeReducedWaterCapture(fragmentSource);
        }
        if (HalfDiffuseRenderer.isCapture(pipeline) && isAdvancedFlavor(flavor)) {
            String guard = "if (((device uint*)&metallumLighting.extentAndClusterCap)[0u] > 0u)";
            if (countOccurrences(fragmentSource,guard)==1) {
                fragmentSource=fragmentSource.replace(guard,"if (true)");
            } else {
                com.metallum.Metallum.LOGGER.info("HALF_DIFFUSE_LEAN_SHADER guard unavailable");
            }
        }
        if (reactive) {
            validateL8ReactiveMslOutputs(fragmentSource);
        } else if (temporal) {
            validateL6TemporalMslOutputs(fragmentSource);
        }
        if (glassOptics) {
            fragmentSource = GlassOpticsShader.bindTransmissionOutput(fragmentSource, reactive || temporal);
        }
        if (sparseSolidMiss) {
            validateSparseSolidMissOutputs(fragmentSource, SPARSE_SOLID_MISS_OUTPUT_LOCATIONS);
        } else if (sparseErase) {
            validateSparseSolidMissOutputs(fragmentSource, Map.of(SparseSolidEraseShaderPatcher.OUTPUT, 2));
        }
        if (fragmentSource.contains(CloudAppearanceShader.EDGE_VARYING)
                && net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("distanthorizons")) {
            fragmentSource = DistantCloudDepth.adapt(fragmentSource);
        }
        SignedMetalLabOutputs.validate(fragmentSource,signedMetalLab);
        if (signedMetalLab && device.signedMetalLabModuleKind(fragmentSpirv) == SignedMetalLabWriterKind.NONE)
            throw new ShaderCompileException("Signed metal lab source/module classification missing");
        String vertexEntryPoint = extractEntryPoint(vertexMsl.source(), VERTEX_ENTRY_PATTERN, "main0");
        String fragmentEntryPoint = extractEntryPoint(fragmentSource, FRAGMENT_ENTRY_PATTERN, "main0");
        List<MetalCompiledRenderPipeline.ResourceBinding> resources = List.copyOf(
                buildResourceBindings(layoutEntries, vertexMsl, fragmentMsl)
        );
        if (!nativeBindings.isEmpty()) {
            var reflected = new HashSet<>(resources.stream().map(MetalCompiledRenderPipeline.ResourceBinding::name).toList());
            var canonical = new HashSet<>(nativeBindings.stream().map(MetalCompiledRenderPipeline.ResourceBinding::name).toList());
            if (!reflected.equals(canonical)) {
                throw new ShaderCompileException("Terrain variant descriptors differ: " + reflected + " / " + canonical);
            }
        }
        String vertexSource = vertexMsl.source();
        if ("distanthorizons".equals(pipeline.getLocation().getNamespace())) {
            fragmentSource = DistantWaterShader.adapt(pipeline.getLocation().getPath(), fragmentSource);
            vertexSource = DistantHorizonsLighting.adapt(pipeline.getLocation().getNamespace(),
                    pipeline.getLocation().getPath(), MetalCompiledRenderPipeline.firstAvailableVertexBufferSlot(resources),
                    vertexSource);
            if (DistantHorizonsLighting.supportsWaterOpacity(pipeline.getLocation().getPath(), vertexSource, fragmentSource)) {
                vertexSource = DistantHorizonsLighting.waterVertex(vertexSource);
                fragmentSource = DistantHorizonsLighting.waterFragment(fragmentSource);
            }
        }
        return new MetalCompiledRenderPipeline.ShaderVariantSource(
                vertexSource,
                fragmentSource,
                vertexEntryPoint,
                fragmentEntryPoint,
                nativeBindings.isEmpty() ? resources : nativeBindings,
                fragmentSource.contains("[[color(1)]]"),
                signedMetalLab ? device.signedMetalLabModuleKind(fragmentSpirv) : SignedMetalLabWriterKind.NONE
        );
    }

    private static final String REDUCED_WATER_CAPTURE_GUARD =
            "if (((device uint*)&metallumLighting.extentAndClusterCap)[0u] > 0u)";

    /** The nonempty-scene guard is invariant for an admitted capture PSO; folding it lets Metal DCE the full shade path. */
    static String specializeReducedWaterCapture(final String source) {
        if (countOccurrences(source, REDUCED_WATER_CAPTURE_GUARD) != 1
                || countOccurrences(source, "metallumCaptureReducedWaterV1(") != 2) {
            throw new IllegalStateException("Reduced water capture specialization anchor changed");
        }
        return source.replace(REDUCED_WATER_CAPTURE_GUARD, "if (true)");
    }

    /**
     * SPIRV-Cross drops the GLSL/SPIR-V no-unroll hint when emitting MSL. Preserve the pragma when
     * the legacy L6 DDA helper survives dead-code elimination; the cached runtime path has no
     * fragment traversal loop, so a module without that helper is canonical too.
     */
    static String preserveVoxelShadowTraversalLoop(final String source) {
        Objects.requireNonNull(source, "source");
        int loopCount = countOccurrences(source, VOXEL_TRAVERSAL_LOOP_MSL);
        if (loopCount == 0 && !source.contains(VOXEL_TRAVERSAL_LOOP_NO_UNROLL_MSL)) {
            return source;
        }
        if (loopCount != 1 || source.contains(VOXEL_TRAVERSAL_LOOP_NO_UNROLL_MSL)) {
            throw new IllegalStateException(
                    "Advanced MSL exposed a non-canonical legacy L6 traversal loop"
            );
        }
        String patched = source.replace(
                VOXEL_TRAVERSAL_LOOP_MSL,
                VOXEL_TRAVERSAL_LOOP_NO_UNROLL_MSL
        );
        if (countOccurrences(patched, VOXEL_TRAVERSAL_LOOP_NO_UNROLL_MSL) != 1) {
            throw new IllegalStateException("Could not preserve the L6 traversal loop");
        }
        return patched;
    }

    private static void seedCanonicalLayout(
            final List<VulkanBindGroupLayout.Entry> entries,
            final List<MetalCompiledRenderPipeline.ResourceBinding> resources
    ) {
        for (MetalCompiledRenderPipeline.ResourceBinding resource : resources) {
            if (resource.name().equals("push_constants")) {
                continue;
            }
            VulkanBindGroupEntryType type = switch (resource.kind()) {
                case UNIFORM_BUFFER -> VulkanBindGroupEntryType.UNIFORM_BUFFER;
                case SAMPLED_IMAGE -> VulkanBindGroupEntryType.SAMPLED_IMAGE;
                case TEXEL_BUFFER -> VulkanBindGroupEntryType.TEXEL_BUFFER;
            };
            addBindingIfAbsent(entries, type, resource.name(), resource.texelBufferFormat());
        }
    }

    private static void validateUtilityVariantLayout(
            final RenderPipeline pipeline,
            final MetalCompiledRenderPipeline.ShaderVariantSource legacy,
            final MetalCompiledRenderPipeline.ShaderVariantSource shadow
    ) {
        if (shadow.semanticOutput() || legacy.resources().size() != shadow.resources().size()) {
            throw new IllegalStateException(
                    "Terrain utility variant changed the canonical resource count for "
                            + pipeline.getLocation()
            );
        }
        for (int index = 0; index < legacy.resources().size(); index++) {
            MetalCompiledRenderPipeline.ResourceBinding expected = legacy.resources().get(index);
            MetalCompiledRenderPipeline.ResourceBinding actual = shadow.resources().get(index);
            if (expected.kind() != actual.kind()
                    || !expected.name().equals(actual.name())
                    || expected.bindingIndex() != actual.bindingIndex()
                    || !Objects.equals(expected.texelBufferFormat(), actual.texelBufferFormat())) {
                throw new IllegalStateException(
                        "Terrain utility variant changed canonical binding " + index + " for "
                                + pipeline.getLocation() + ": expected=" + expected
                                + ", actual=" + actual
                );
            }
        }
    }

    private static IntermediaryShaderModule withoutExternalShadowSamplers(
            final IntermediaryShaderModule module,
            final HdrShaderFlavor flavor
    ) {
        return withoutExternalShadowSamplers(module, flavor, false);
    }

    private static IntermediaryShaderModule withoutExternalShadowSamplers(
            final IntermediaryShaderModule module,
            final HdrShaderFlavor flavor,
            final boolean nonWaterTerrain
    ) {
        if (!isAdvancedFlavor(flavor)) {
            return module;
        }
        var filtered = module.samplers().stream()
                .filter(sampler -> !AdvancedDirectLightingShaderPatcher
                        .isExternalShadowSampler(sampler.name()))
                .toList();
        int removed = module.samplers().size() - filtered.size();
        boolean isAmbientOnly = flavor == HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY;
        if (isAmbientOnly) {
            if (removed == 0) {
                return module;
            }
            boolean geometryMirrorOnly = removed == 1 && GeometryReflectionRuntime.layoutEnabled()
                    && module.samplers().stream().anyMatch(sampler -> AdvancedDirectLightingShaderPatcher
                    .PLANAR_REFLECTION_SAMPLER.equals(sampler.name()));
            if (!geometryMirrorOnly) {
                throw new IllegalStateException("Ambient-only Advanced fragment exposes unexpected external shadow samplers");
            }
        } else {
            // Diagnostic L4 ablation leaves the original declarations in the module.
            int expectedRemoved = AdvancedDirectLightingShaderPatcher.totalExternalSamplerCount();
            boolean strippedReflectionOnly = nonWaterTerrain
                    && removed >= AdvancedDirectLightingShaderPatcher.externalShadowSamplerCount()
                    && removed <= expectedRemoved;
            if (removed != expectedRemoved && !strippedReflectionOnly) {
                throw new IllegalStateException(
                        "Advanced fragment must expose exactly " + expectedRemoved
                                + " external L4/cloud shadow samplers (removed " + removed + ")"
                );
            }
        }
        return new IntermediaryShaderModule(
                module.name(),
                module.spirv(),
                module.uniformBuffers(),
                filtered,
                module.outputs(),
                module.inputs()
        );
    }

    /** Temporal history is native-owned just like the existing L4 samplers; it must not enter
     * Mojang's canonical bind group or parity comparisons. */
    private static IntermediaryShaderModule withoutExternalL6TemporalResources(
            final IntermediaryShaderModule module,
            final HdrShaderFlavor flavor
    ) {
        if (flavor != HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL) {
            return module;
        }
        var samplers = module.samplers().stream()
                .filter(sampler -> !L6TemporalShaderPatcher.HISTORY_SAMPLER.equals(sampler.name()))
                .toList();
        // The params declaration is an SSBO, so Mojang's intermediary layout does not
        // expose it in uniformBuffers. Its exact native slot and byte layout are checked
        // later against generated MSL; only the sampled history enters this sampler list.
        if (samplers.size() + 1 != module.samplers().size()) {
            throw new IllegalStateException(
                    "L6 temporal shader did not expose exactly one native history sampler"
                            + "; samplers=" + module.samplers().stream().map(SpvSampler::name).toList()
            );
        }
        return new IntermediaryShaderModule(
                module.name(), module.spirv(), module.uniformBuffers(), samplers,
                module.outputs(), module.inputs()
        );
    }

    private static IntermediaryShaderModule withoutCloudContactDepth(final IntermediaryShaderModule module) {
        var samplers = module.samplers();
        if (samplers.stream().noneMatch(sampler -> CloudAppearanceShader.CONTACT_DEPTH_TEXTURE.equals(sampler.name()))) {
            return module;
        }
        var declared = samplers.stream()
                .filter(sampler -> !CloudAppearanceShader.CONTACT_DEPTH_TEXTURE.equals(sampler.name()))
                .toList();
        return new IntermediaryShaderModule(module.name(), module.spirv(), module.uniformBuffers(), declared,
                module.outputs(), module.inputs());
    }

    /**
     * Reflection textures are native-owned external vertex bindings, not ordinary pipeline
     * descriptors. Keep the GLSL name in SPIR-V so MSL declares slot 10, but omit it
     * from the canonical bind group (which otherwise tries to create Java-owned samplers).
     */
    private static IntermediaryShaderModule withoutExternalVertexReflectionSamplers(
            final IntermediaryShaderModule module,
            final HdrShaderFlavor flavor
    ) {
        if (!isAdvancedFlavor(flavor)) {
            return module;
        }
        var filtered = module.samplers().stream()
                .filter(sampler -> !VertexReflectionExperiment.isExperimentSampler(sampler.name()))
                .filter(sampler -> !GiReceiverBindingAbi.isExternalSampler(sampler.name()))
                .filter(sampler -> !com.metallum.client.lighting.reflection.geometry.ChestReflectionBindingAbi.SAMPLER.equals(sampler.name()))
                .filter(sampler -> !com.metallum.client.lighting.reflection.geometry.GeometryReflectionEntityTextureArray.GLSL_SAMPLER.equals(sampler.name()))
                .filter(sampler -> !com.metallum.client.lighting.reflection.geometry.GeometryWaterRefractionShader.isExternalSampler(sampler.name()))
                .filter(sampler -> !GlassOpticsShader.PYRAMID_TEXTURE.equals(sampler.name()))
                .filter(sampler -> !WaterStarReflection.SAMPLER.equals(sampler.name()))
                .filter(sampler -> !"metallumHalfDiffuseTextureV1".equals(sampler.name()))
                .filter(sampler -> !com.metallum.client.material.labpbr.LabPbrBindingAbi.isExternalSampler(sampler.name()))
                .toList();
        if (filtered.size() == module.samplers().size()) {
            return module;
        }
        return new IntermediaryShaderModule(
                module.name(),
                module.spirv(),
                module.uniformBuffers(),
                filtered,
                module.outputs(),
                module.inputs()
        );
    }

    private static ShaderDefines withVertexReflectionDefine(final ShaderDefines defines) {
        var builder = ShaderDefines.builder();
        for (String flag : defines.flags()) {
            builder.define(flag);
        }
        for (var entry : defines.values().entrySet()) {
            builder.define(entry.getKey(), entry.getValue());
        }
        builder.define("METALLUM_VERTEX_REFLECTION", 1);
        return builder.build();
    }

    static boolean isSodiumReflectionTerrainPipeline(
            final Identifier location,
            final Identifier vertex,
            final Identifier fragment
    ) {
        return "sodium".equals(location.getNamespace())
                && ("pipeline/solid_terrain".equals(location.getPath())
                || "pipeline/cutout_terrain".equals(location.getPath())
                || "pipeline/translucent_terrain".equals(location.getPath()))
                && "sodium".equals(vertex.getNamespace())
                && AdvancedDirectLightingShaderPatcher.SODIUM_TERRAIN_PATH.equals(vertex.getPath())
                && "sodium".equals(fragment.getNamespace())
                && AdvancedDirectLightingShaderPatcher.SODIUM_TERRAIN_PATH.equals(fragment.getPath());
    }

    static boolean isSodiumReflectionTerrainPipeline(final RenderPipeline pipeline) {
        return isSodiumReflectionTerrainPipeline(
                pipeline.getLocation(), pipeline.getVertexShader(), pipeline.getFragmentShader()
        );
    }

    private static void validateVariantParity(
            final MetalDevice device,
            final RenderPipeline pipeline,
            final HdrShaderFlavor flavor,
            final MetalCompiledRenderPipeline.ShaderVariantSource legacy,
            final MetalCompiledRenderPipeline.ShaderVariantSource variant
    ) {
        if (!legacy.resources().equals(variant.resources())) {
            throw new IllegalStateException(
                    "HDR shader variants changed resource layout for pipeline " + pipeline.getLocation()
                            + ": legacy=" + legacy.resources()
                            + ", " + flavor + "=" + variant.resources()
            );
        }
        if (flavor == HdrShaderFlavor.METALLUM
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY) {
            boolean reactive = flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE
                    || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY;
            boolean temporal = flavor == HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL;
            if (variant.semanticOutput() != (reactive || temporal)) {
                throw new IllegalStateException(
                        flavor + " variant has the wrong auxiliary attachment contract for pipeline "
                                + pipeline.getLocation()
                );
            }
            if (isAdvancedFlavor(flavor) && variant.terrainSpecialization() == null) {
                validateAdvancedLightingBindings(pipeline, flavor, variant, device.usesTwoCascadeTerrainPso(pipeline));
            }
        } else if (flavor != HdrShaderFlavor.LEGACY_HDR_SEMANTIC
                && flavor != HdrShaderFlavor.SCENE_RASTER_LINEAR
                && flavor != HdrShaderFlavor.SCENE_POST_LINEAR
                && legacy.semanticOutput() != variant.semanticOutput()) {
            throw new IllegalStateException(
                    "HDR shader variants changed semantic attachment output for pipeline " + pipeline.getLocation()
            );
        }
    }

    /**
     * Shader compilation is allowed to enumerate otherwise-identical resources in a different
     * order after source patching. Rebinding must use a canonical order so every flavor retains
     * the same numeric Metal layout.
     */
    static void canonicalizeLayoutEntries(final List<VulkanBindGroupLayout.Entry> entries) {
        entries.sort(Comparator
                .comparing((VulkanBindGroupLayout.Entry entry) -> entry.type().ordinal())
                .thenComparing(VulkanBindGroupLayout.Entry::name));
    }

    private static void validateAdvancedLightingBindings(
            final RenderPipeline pipeline,
            final HdrShaderFlavor flavor,
            final MetalCompiledRenderPipeline.ShaderVariantSource variant,
            final boolean twoCascades
    ) {
        boolean giReceiver = GiReceiverRuntime.isRequested()
                && isSodiumReflectionTerrainPipeline(pipeline);
        if (variant.fragmentMsl().contains(WaterStarReflection.SAMPLER)) {
            WaterStarReflection.validateMsl(variant.fragmentMsl());
            for (MetalCompiledRenderPipeline.ResourceBinding binding : variant.resources()) {
                if (binding.kind() == MetalCompiledRenderPipeline.ResourceKind.SAMPLED_IMAGE
                        && (binding.stageMask() & MetalCompiledRenderPipeline.STAGE_FRAGMENT) != 0
                        && binding.bindingIndex() == WaterStarReflection.SLOT) {
                    throw new IllegalStateException("Water stars overlap canonical fragment sampler " + binding.name());
                }
            }
        }
        if (variant.fragmentMsl().contains(com.metallum.client.material.labpbr.LabPbrBindingAbi.SPECULAR_SAMPLER)) {
            if (variant.fragmentMsl().contains(com.metallum.client.material.labpbr.LabPbrBindingAbi.NORMAL_SAMPLER)) {
                com.metallum.client.material.labpbr.LabPbrBindingAbi.validateMsl(variant.fragmentMsl());
            } else {
                com.metallum.client.material.labpbr.LabPbrBindingAbi.validateSpecularOnlyMsl(variant.fragmentMsl());
            }
            for (MetalCompiledRenderPipeline.ResourceBinding binding : variant.resources()) {
                if (binding.kind() == MetalCompiledRenderPipeline.ResourceKind.SAMPLED_IMAGE
                        && com.metallum.client.material.labpbr.LabPbrBindingAbi.ownsTextureSlot(binding.bindingIndex())) {
                    throw new IllegalStateException("LabPBR external texture overlaps canonical sampler " + binding.name());
                }
            }
        }
        if (variant.fragmentMsl().contains("metallumChestAtlasV1")) {
            com.metallum.client.lighting.reflection.geometry.ChestReflectionBindingAbi.validateMsl(variant.fragmentMsl());
            for (MetalCompiledRenderPipeline.ResourceBinding binding : variant.resources())
                if(binding.kind()==MetalCompiledRenderPipeline.ResourceKind.SAMPLED_IMAGE && binding.bindingIndex()==5)
                    throw new IllegalStateException("chest atlas external slot5 overlaps canonical sampler " + binding.name());
        }
        if (variant.fragmentMsl().contains(
                com.metallum.client.lighting.reflection.geometry.GeometryReflectionEntityTextureArray.GLSL_SAMPLER)) {
            com.metallum.client.lighting.reflection.geometry.GeometryReflectionEntityTextureArray
                    .validateMsl(variant.fragmentMsl());
        }
        if (variant.fragmentMsl().contains(com.metallum.client.lighting.reflection.geometry.GeometryWaterRefractionShader.COLOR_SAMPLER)) {
            com.metallum.client.lighting.reflection.geometry.GeometryWaterRefractionShader.validateMsl(variant.fragmentMsl());
            for (MetalCompiledRenderPipeline.ResourceBinding binding : variant.resources()) {
                if (binding.kind() == MetalCompiledRenderPipeline.ResourceKind.SAMPLED_IMAGE
                        && (binding.stageMask() & MetalCompiledRenderPipeline.STAGE_FRAGMENT) != 0
                        && (binding.bindingIndex() == com.metallum.client.lighting.reflection.geometry.GeometryWaterRefractionShader.COLOR_SLOT
                        || binding.bindingIndex() == com.metallum.client.lighting.reflection.geometry.GeometryWaterRefractionShader.DEPTH_SLOT)) {
                    throw new IllegalStateException("Water refraction overlaps canonical fragment sampler " + binding.name());
                }
            }
        }
        boolean planarGeometryBase = variant.fragmentMsl().contains(PlanarReflectionBindingAbi.GEOMETRY_BASE_BLOCK);
        if (planarGeometryBase) {
            String marker = "[[buffer(" + PlanarReflectionBindingAbi.GEOMETRY_BASE_BUFFER_SLOT + ")]]";
            if (countOccurrences(variant.fragmentMsl(), marker) != 1) {
                throw new IllegalStateException("Geometry water base has an invalid fragment buffer binding");
            }
        }
        boolean dynamicGeometry = variant.fragmentMsl().contains("MetallumGeometryDynamicModelsV1");
        if (dynamicGeometry && countOccurrences(variant.fragmentMsl(),
                "[[buffer(" + GeometryReflectionDynamicModels.BUFFER_SLOT + ")]]") != 1) {
            throw new IllegalStateException("Geometry dynamic models have an invalid fragment buffer binding");
        }
        boolean pagedGeometry = variant.fragmentMsl().contains("MetallumGeometryTerrainPagesV1");
        if (pagedGeometry && (countOccurrences(variant.fragmentMsl(),
                "[[buffer(" + GeometryReflectionPagedTerrainGpu.ARENA_SLOT + ")]]") != 1
                || countOccurrences(variant.fragmentMsl(),
                "[[buffer(" + GeometryReflectionGpuResources.BUFFER_SLOT + ")]]") != 1)) {
            throw new IllegalStateException("Geometry terrain pages have invalid fragment buffer bindings");
        }
        for (MetalCompiledRenderPipeline.ResourceBinding binding : variant.resources()) {
            if (pagedGeometry && binding.kind() == MetalCompiledRenderPipeline.ResourceKind.UNIFORM_BUFFER
                    && (binding.bindingIndex() == GeometryReflectionPagedTerrainGpu.ARENA_SLOT
                    || binding.bindingIndex() == GeometryReflectionGpuResources.BUFFER_SLOT)) {
                throw new IllegalStateException("Geometry terrain pages overlap canonical binding " + binding.name());
            }
            if (dynamicGeometry && binding.kind() == MetalCompiledRenderPipeline.ResourceKind.UNIFORM_BUFFER
                    && binding.bindingIndex() == GeometryReflectionDynamicModels.BUFFER_SLOT) {
                throw new IllegalStateException("Geometry dynamic models overlap canonical binding " + binding.name());
            }
            if (planarGeometryBase
                    && ((binding.kind() == MetalCompiledRenderPipeline.ResourceKind.UNIFORM_BUFFER
                            && binding.bindingIndex() == PlanarReflectionBindingAbi.GEOMETRY_BASE_BUFFER_SLOT)
                        || (binding.kind() == MetalCompiledRenderPipeline.ResourceKind.SAMPLED_IMAGE
                            && binding.bindingIndex() == PlanarReflectionBindingAbi.TEXTURE_SLOT))) {
                throw new IllegalStateException("Geometry water base overlaps canonical binding " + binding.name());
            }
            if (binding.kind() == MetalCompiledRenderPipeline.ResourceKind.UNIFORM_BUFFER
                    && (AdvancedLightingBindingAbi.ownsFragmentSlot(binding.bindingIndex())
                    || (isSodiumReflectionTerrainPipeline(pipeline)
                        && binding.bindingIndex() == AdvancedLightingBindingAbi.WORLD_LIGHTS_SLOT)
                    || binding.bindingIndex() == EnvironmentShadowBindingAbi.PARAMS_SLOT
                    || VoxelShadowBindingAbi.ownsFragmentSlot(binding.bindingIndex()))) {
                throw new IllegalStateException(
                        "Advanced lighting fragment slot " + binding.bindingIndex()
                                + " collides with pipeline resource " + binding.name()
                                + " for " + pipeline.getLocation()
                );
            }
            if (binding.kind() == MetalCompiledRenderPipeline.ResourceKind.SAMPLED_IMAGE
                    && (EnvironmentShadowBindingAbi.ownsShadowTextureSlot(
                    binding.bindingIndex())
                    || binding.bindingIndex() == CloudShadowBindingAbi.TEXTURE_SLOT)) {
                throw new IllegalStateException(
                        "L4/cloud shadow texture slot " + binding.bindingIndex()
                                + " collides with pipeline resource " + binding.name()
                                + " for " + pipeline.getLocation()
                );
            }
        }
        for (int slot : AdvancedLightingBindingAbi.fragmentSlots()) {
            String marker = "[[buffer(" + slot + ")]]";
            boolean reflectionOwnsVertexSlot = slot == VertexReflectionBindingAbi.PARAMS_BUFFER_SLOT
                    && VertexReflectionExperiment.isLayoutEnabled()
                    && isSodiumReflectionTerrainPipeline(pipeline);
            boolean giOwnsFineTopology = giReceiver && GiLiveRuntime.isRequested()
                    && (slot == 28 || slot == 29);
            if (countOccurrences(variant.fragmentMsl(), marker) != 1
                    || (variant.vertexMsl().contains(marker)
                        && !reflectionOwnsVertexSlot && !giOwnsFineTopology)) {
                throw new IllegalStateException(
                        "Advanced lighting fragment buffer slot " + slot
                                + " is missing, repeated, or visible to the vertex stage for pipeline "
                                + pipeline.getLocation()
                );
            }
        }
        if (isSodiumReflectionTerrainPipeline(pipeline)) {
            String worldLightsMarker = "[[buffer(" + AdvancedLightingBindingAbi.WORLD_LIGHTS_SLOT + ")]]";
            if (countOccurrences(variant.fragmentMsl(), worldLightsMarker) > 1
                    || variant.vertexMsl().contains(worldLightsMarker)) {
                throw new IllegalStateException(
                        "Terrain world-lights fragment buffer slot "
                                + AdvancedLightingBindingAbi.WORLD_LIGHTS_SLOT
                                + " is repeated or visible to the vertex stage for pipeline "
                                + pipeline.getLocation()
                );
            }
        }
        VertexReflectionBindingAbi.validateMsl(
                variant.vertexMsl(),
                variant.fragmentMsl(),
                VertexReflectionExperiment.isLayoutEnabled()
                        && isSodiumReflectionTerrainPipeline(pipeline)
        );
        GiReceiverBindingAbi.validateMsl(
                variant.vertexMsl(),
                variant.fragmentMsl(),
                giReceiver,
                GiLiveRuntime.isRequested() ? 3 : 1
        );
        String visibilityCacheMarker = "[[buffer("
                + VoxelShadowBindingAbi.VISIBILITY_CACHE_BUFFER_SLOT + ")]]";
        if (countOccurrences(variant.fragmentMsl(), visibilityCacheMarker) != 1
                || variant.vertexMsl().contains(visibilityCacheMarker)) {
            throw new IllegalStateException(
                    "L6 visibility-cache buffer is missing, repeated, or visible to the vertex stage for "
                            + pipeline.getLocation()
            );
        }
        for (int slot = VoxelShadowBindingAbi.PROXY_BUFFER_SLOT;
             slot <= VoxelShadowBindingAbi.PARAMS_BUFFER_SLOT;
             slot++) {
            String marker = "[[buffer(" + slot + ")]]";
            boolean vertexFieldOwnsVoxelParams = slot == VoxelShadowBindingAbi.PARAMS_BUFFER_SLOT
                    && ((VertexReflectionExperiment.isLayoutEnabled()
                    && isSodiumReflectionTerrainPipeline(pipeline)) || giReceiver);
            boolean diagnosticProxyRemoved = slot == VoxelShadowBindingAbi.PROXY_BUFFER_SLOT
                    && com.metallum.client.benchmark.DiagnosticAblationMode
                    .getSystemCurrent().l6NoProxy() == 1;
            if (diagnosticProxyRemoved
                    && !variant.fragmentMsl().contains(marker)
                    && !variant.vertexMsl().contains(marker)) {
                continue;
            }
            if (countOccurrences(variant.fragmentMsl(), marker) != 1
                    || (variant.vertexMsl().contains(marker) && !vertexFieldOwnsVoxelParams)) {
                throw new IllegalStateException(
                        "L6 active local-shadow fragment buffer slot " + slot
                                + " is missing, repeated, or visible to the vertex stage for pipeline "
                                + pipeline.getLocation()
                );
            }
        }
        for (int slot = VoxelShadowBindingAbi.OCCUPANCY_TEXTURE_0_SLOT;
             slot <= VoxelShadowBindingAbi.METADATA_BUFFER_2_SLOT;
             slot++) {
            String marker = "[[buffer(" + slot + ")]]";
            boolean g5OwnsVertexParams = giReceiver
                    && slot == GiReceiverLayout.PARAMS_BUFFER_SLOT;
            if (variant.fragmentMsl().contains(marker)
                    || (variant.vertexMsl().contains(marker) && !g5OwnsVertexParams)
                    || (g5OwnsVertexParams
                    && countOccurrences(variant.vertexMsl(), marker) != 1)) {
                throw new IllegalStateException(
                        "L6 unreachable exact-DDA buffer slot " + slot
                                + " survived production compilation for pipeline "
                                + pipeline.getLocation()
                );
            }
        }
        String shadowReferenceMarker = "[[buffer("
                + VoxelShadowBindingAbi.SHADOW_REF_BUFFER_SLOT + ")]]";
        if (countOccurrences(variant.fragmentMsl(), shadowReferenceMarker) != 1
                || variant.vertexMsl().contains(shadowReferenceMarker)) {
            throw new IllegalStateException(
                    "L6 shadow-reference buffer is missing, repeated, or visible to the vertex stage for "
                            + pipeline.getLocation()
            );
        }
        String environmentMarker = "[[buffer("
                + EnvironmentShadowBindingAbi.PARAMS_SLOT + ")]]";
        boolean reflectionOwnsVertexEnvironment = VertexReflectionExperiment.isLayoutEnabled()
                && isSodiumReflectionTerrainPipeline(pipeline);
        if (countOccurrences(variant.fragmentMsl(), environmentMarker) != 1
                || countOccurrences(variant.vertexMsl(), environmentMarker)
                != (reflectionOwnsVertexEnvironment ? 1 : 0)) {
            throw new IllegalStateException(
                    "L4 environment buffer is missing, repeated, or has the wrong stage visibility for "
                        + pipeline.getLocation()
            );
        }
        if (flavor == HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL) {
            String temporalBuffer = "[[buffer("
                    + AdvancedLightingBindingAbi.L6_TEMPORAL_PARAMS_SLOT + ")]]";
            String temporalTexture = "[[texture("
                    + AdvancedLightingBindingAbi.L6_TEMPORAL_HISTORY_SLOT + ")]]";
            String temporalSampler = "[[sampler("
                    + AdvancedLightingBindingAbi.L6_TEMPORAL_HISTORY_SLOT + ")]]";
            if (countOccurrences(variant.fragmentMsl(), temporalBuffer) != 1
                    || countOccurrences(variant.fragmentMsl(), temporalTexture) != 1
                    || countOccurrences(variant.fragmentMsl(), temporalSampler) != 1
                    || variant.vertexMsl().contains(temporalBuffer)
                    || variant.vertexMsl().contains(temporalTexture)
                    || variant.vertexMsl().contains(temporalSampler)) {
                throw new IllegalStateException(
                        "L6 temporal native bindings are not fragment-only/canonical for "
                                + pipeline.getLocation()
                );
            }
        }
        boolean isAmbientOnly = flavor == HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY;
        if (isAmbientOnly || flavor == HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY) {
            for (int slot : EnvironmentShadowBindingAbi.shadowTextureSlots()) {
                String textureMarker = "[[texture(" + slot + ")]]";
                String samplerMarker = "[[sampler(" + slot + ")]]";
                if (variant.fragmentMsl().contains(textureMarker)
                        || variant.fragmentMsl().contains(samplerMarker)
                        || variant.vertexMsl().contains(textureMarker)
                        || variant.vertexMsl().contains(samplerMarker)) {
                    throw new IllegalStateException(
                            flavor + " fragment retained L4 shadow texture/sampler slot " + slot
                                    + " for " + pipeline.getLocation()
                    );
                }
            }
            String cloudTextureMarker = "[[texture(" + CloudShadowBindingAbi.TEXTURE_SLOT + ")]]";
            String cloudSamplerMarker = "[[sampler(" + CloudShadowBindingAbi.TEXTURE_SLOT + ")]]";
            if (variant.fragmentMsl().contains(cloudTextureMarker)
                    || variant.fragmentMsl().contains(cloudSamplerMarker)
                    || variant.vertexMsl().contains(cloudTextureMarker)
                    || variant.vertexMsl().contains(cloudSamplerMarker)) {
                throw new IllegalStateException(
                        flavor + " fragment retained Cloud shadow texture/sampler slot "
                                + CloudShadowBindingAbi.TEXTURE_SLOT + " for " + pipeline.getLocation()
                );
            }
            return;
        }
        boolean ablateL4 = com.metallum.client.benchmark.DiagnosticAblationMode.getSystemCurrent().ablateL4() == 1;
        if (ablateL4) {
            // The diagnostic define makes the L4 receiver branch a compile-time
            // no-op.  SPIRV-Cross is allowed to retain unused declarations in
            // either stage, so their exact shape is not a correctness invariant.
            return;
        }
        for (int slot : EnvironmentShadowBindingAbi.shadowTextureSlots()) {
            String textureMarker = "[[texture(" + slot + ")]]";
            String samplerMarker = "[[sampler(" + slot + ")]]";
            int expected = twoCascades && slot == EnvironmentShadowBindingAbi.SHADOW_TEXTURE_2_SLOT ? 0 : 1;
            if (countOccurrences(variant.fragmentMsl(), textureMarker) != expected
                    || countOccurrences(variant.fragmentMsl(), samplerMarker) != expected
                    || variant.vertexMsl().contains(textureMarker)
                    || variant.vertexMsl().contains(samplerMarker)) {
                throw new IllegalStateException(
                        "L4 shadow texture/sampler slot " + slot
                                + " does not match the cascade budget or is visible to the vertex stage for "
                                + pipeline.getLocation()
                );
            }
        }
        String cloudTextureMarker = "[[texture(" + CloudShadowBindingAbi.TEXTURE_SLOT + ")]]";
        String cloudSamplerMarker = "[[sampler(" + CloudShadowBindingAbi.TEXTURE_SLOT + ")]]";
        if (countOccurrences(variant.fragmentMsl(), cloudTextureMarker) != 1
                || countOccurrences(variant.fragmentMsl(), cloudSamplerMarker) != 1
                || variant.vertexMsl().contains(cloudTextureMarker)
                || variant.vertexMsl().contains(cloudSamplerMarker)) {
            throw new IllegalStateException(
                    "Cloud shadow texture/sampler slot " + CloudShadowBindingAbi.TEXTURE_SLOT
                            + " is missing, repeated, or visible to the vertex stage for "
                            + pipeline.getLocation()
            );
        }
    }

    private static int countOccurrences(final String source, final String marker) {
        int count = 0;
        int cursor = 0;
        while ((cursor = source.indexOf(marker, cursor)) >= 0) {
            count++;
            cursor += marker.length();
        }
        return count;
    }

    private static boolean isAdvancedLightingReceiverPipeline(final RenderPipeline pipeline) {
        var vertex = pipeline.getVertexShader();
        var fragment = pipeline.getFragmentShader();
        boolean sodiumTerrain = vertex.getNamespace().equals("sodium")
                && fragment.getNamespace().equals("sodium")
                && vertex.getPath().equals(AdvancedDirectLightingShaderPatcher.SODIUM_TERRAIN_PATH)
                && fragment.getPath().equals(AdvancedDirectLightingShaderPatcher.SODIUM_TERRAIN_PATH);
        boolean vanillaEntity = vertex.getNamespace().equals("minecraft")
                && fragment.getNamespace().equals("minecraft")
                && vertex.getPath().equals(AdvancedDirectLightingShaderPatcher.VANILLA_ENTITY_PATH)
                && fragment.getPath().equals(AdvancedDirectLightingShaderPatcher.VANILLA_ENTITY_PATH);
        boolean endPortal = vertex.getNamespace().equals("minecraft")
                && fragment.getNamespace().equals("minecraft")
                && vertex.getPath().equals(AdvancedDirectLightingShaderPatcher.VANILLA_END_PORTAL_PATH)
                && fragment.getPath().equals(AdvancedDirectLightingShaderPatcher.VANILLA_END_PORTAL_PATH);
        return sodiumTerrain || vanillaEntity || endPortal;
    }

    private static boolean isSodiumTerrainReceiverPipeline(final RenderPipeline pipeline) {
        var vertex = pipeline.getVertexShader();
        var fragment = pipeline.getFragmentShader();
        return vertex.getNamespace().equals("sodium")
                && fragment.getNamespace().equals("sodium")
                && vertex.getPath().equals(AdvancedDirectLightingShaderPatcher.SODIUM_TERRAIN_PATH)
                && fragment.getPath().equals(AdvancedDirectLightingShaderPatcher.SODIUM_TERRAIN_PATH);
    }

    private static boolean isSodiumOpaqueTerrainReceiverPipeline(final RenderPipeline pipeline) {
        return isSodiumTerrainReceiverPipeline(pipeline)
                && "sodium".equals(pipeline.getLocation().getNamespace())
                && "pipeline/solid_terrain".equals(pipeline.getLocation().getPath());
    }

    private static boolean isAdvancedFlavor(final HdrShaderFlavor flavor) {
        return flavor == HdrShaderFlavor.METALLUM_ADVANCED
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_L6_TEMPORAL
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY;
    }

    private static boolean isSunShadowCasterPipeline(final RenderPipeline pipeline) {
        var vertex = pipeline.getVertexShader();
        var fragment = pipeline.getFragmentShader();
        boolean sodiumTerrain = vertex.getNamespace().equals("sodium")
                && fragment.getNamespace().equals("sodium")
                && vertex.getPath().equals(AdvancedDirectLightingShaderPatcher.SODIUM_TERRAIN_PATH)
                && fragment.getPath().equals(AdvancedDirectLightingShaderPatcher.SODIUM_TERRAIN_PATH);
        boolean vanillaEntity = vertex.getNamespace().equals("minecraft")
                && fragment.getNamespace().equals("minecraft")
                && vertex.getPath().equals(AdvancedDirectLightingShaderPatcher.VANILLA_ENTITY_PATH)
                && fragment.getPath().equals(AdvancedDirectLightingShaderPatcher.VANILLA_ENTITY_PATH);
        return sodiumTerrain || vanillaEntity || NativeTerrainRaster.isVanillaTerrain(pipeline);
    }

    private static HdrPipelinePolicy.Role classifyPipeline(final RenderPipeline pipeline) {
        var location = pipeline.getLocation();
        var vertexShader = pipeline.getVertexShader();
        var fragmentShader = pipeline.getFragmentShader();
        return HdrPipelinePolicy.classify(
                location.getNamespace(),
                location.getPath(),
                vertexShader.getNamespace(),
                vertexShader.getPath(),
                fragmentShader.getNamespace(),
                fragmentShader.getPath()
        );
    }

    private static void addToBindGroup(
            final List<VulkanBindGroupLayout.Entry> entries,
            final IntermediaryShaderModule shader,
            final RenderPipeline pipeline
    ) throws ShaderCompileException {
        List<UniformDescription> uniforms = BindGroupLayout.flattenUniforms(pipeline.getBindGroupLayouts());
        List<String> samplers = BindGroupLayout.flattenSamplers(pipeline.getBindGroupLayouts());
        for (SpvUniformBuffer buffer : shader.uniformBuffers()) {
            String name = buffer.name();
            if (findUniform(uniforms, name) == null && !BUILT_IN_UNIFORMS.contains(name)) {
                throw new ShaderCompileException("Unable to find shader defined uniform (" + name + ")");
            }
            addBindingIfAbsent(entries, VulkanBindGroupEntryType.UNIFORM_BUFFER, name, null);
        }

        for (SpvSampler sampler : shader.samplers()) {
            String name = sampler.name();
            UniformDescription uniform = findUniform(uniforms, name);
            int dimensions = sampler.dimensions();
            if (uniform != null) {
                if (dimensions != Spv.SpvDimBuffer) {
                    throw new ShaderCompileException("UTB (" + name + ") must have type of SpvDimBuffer");
                }
                addBindingIfAbsent(entries, VulkanBindGroupEntryType.TEXEL_BUFFER, name, uniform.gpuFormat());
            } else {
                if (!samplers.contains(name)) {
                    throw new ShaderCompileException("Unable to find shader defined uniform (" + name + ")");
                }
                if (dimensions != Spv.SpvDim2D && dimensions != Spv.SpvDimCube) {
                    throw new ShaderCompileException("Sampled texture (" + name + ") must have type of SpvDim2D or SpvDimCube");
                }
                addBindingIfAbsent(entries, VulkanBindGroupEntryType.SAMPLED_IMAGE, name, null);
            }
        }
    }

    @Nullable
    private static UniformDescription findUniform(final List<UniformDescription> uniforms, final String name) {
        for (UniformDescription uniform : uniforms) {
            if (uniform.name().equals(name)) {
                return uniform;
            }
        }
        return null;
    }

    private static void addBindingIfAbsent(
            final List<VulkanBindGroupLayout.Entry> entries,
            final VulkanBindGroupEntryType type,
            final String name,
            @Nullable final GpuFormat texelBufferFormat
    ) {
        for (VulkanBindGroupLayout.Entry entry : entries) {
            if (entry.type() == type && entry.name().equals(name)) {
                return;
            }
        }
        entries.add(new VulkanBindGroupLayout.Entry(type, name, texelBufferFormat));
    }

    private static List<String> tolerateUnprovidedInputs(final List<String> provided, final List<SpvVariable> shaderInputs) {
        List<String> result = null;
        for (SpvVariable input : shaderInputs) {
            String name = input.name();
            if (!provided.contains(name)) {
                if (result == null) {
                    result = new ArrayList<>(provided);
                }
                if (!result.contains(name)) {
                    result.add(name);
                }
            }
        }
        return result == null ? provided : result;
    }

    private static List<String> extractVariableNames(final List<SpvVariable> variables) {
        List<String> names = new ArrayList<>(variables.size());
        for (SpvVariable variable : variables) {
            names.add(variable.name());
        }
        return names;
    }

    private static String extractEntryPoint(final String msl, final Pattern pattern, final String fallback) {
        Matcher matcher = pattern.matcher(msl);
        return matcher.find() ? matcher.group(1) : fallback;
    }

    private static List<MetalCompiledRenderPipeline.ResourceBinding> buildResourceBindings(
            final List<VulkanBindGroupLayout.Entry> entries,
            final MslShader vertexMsl,
            final MslShader fragmentMsl
    ) {
        List<MetalCompiledRenderPipeline.ResourceBinding> resources = new ArrayList<>(entries.size() + 1);
        for (int index = 0; index < entries.size(); index++) {
            VulkanBindGroupLayout.Entry entry = entries.get(index);
            MetalCompiledRenderPipeline.ResourceKind kind = switch (entry.type()) {
                case UNIFORM_BUFFER -> MetalCompiledRenderPipeline.ResourceKind.UNIFORM_BUFFER;
                case SAMPLED_IMAGE -> MetalCompiledRenderPipeline.ResourceKind.SAMPLED_IMAGE;
                case TEXEL_BUFFER -> MetalCompiledRenderPipeline.ResourceKind.TEXEL_BUFFER;
            };
            GpuFormat texelFormat = entry.type() == VulkanBindGroupLayout.VulkanBindGroupEntryType.TEXEL_BUFFER ? entry.texelBufferFormat() : null;
            resources.add(new MetalCompiledRenderPipeline.ResourceBinding(kind, entry.name(), index, stageMask(entry.name(), vertexMsl, fragmentMsl), texelFormat));
        }

        int pushConstantStageMask = (vertexMsl.hasPushConstants() ? MetalCompiledRenderPipeline.STAGE_VERTEX : 0)
                | (fragmentMsl.hasPushConstants() ? MetalCompiledRenderPipeline.STAGE_FRAGMENT : 0);
        if (pushConstantStageMask != 0) {
            resources.add(new MetalCompiledRenderPipeline.ResourceBinding(
                    MetalCompiledRenderPipeline.ResourceKind.UNIFORM_BUFFER,
                    "push_constants",
                    entries.size(),
                    pushConstantStageMask,
                    null
            ));
        }
        return resources;
    }

    private static int stageMask(
            final String name,
            final MslShader vertexMsl,
            final MslShader fragmentMsl
    ) {
        int mask = 0;
        if (vertexMsl.activeResources().contains(name)) {
            mask |= MetalCompiledRenderPipeline.STAGE_VERTEX;
        }
        if (fragmentMsl.activeResources().contains(name)) {
            mask |= MetalCompiledRenderPipeline.STAGE_FRAGMENT;
        }
        if (mask == 0) {
            mask = MetalCompiledRenderPipeline.STAGE_ALL;
        }

        return mask;
    }

    private static Map<String, GpuFormat> vertexAttributeFormats(final RenderPipeline pipeline) {
        Map<String, GpuFormat> formats = new LinkedHashMap<>();
        for (VertexFormat binding : pipeline.getVertexFormatBindings()) {
            if (binding != null) {
                for (VertexFormatElement element : binding.getElements()) {
                    formats.putIfAbsent(element.name(), element.format());
                }
            }
        }
        return formats;
    }

    private static void registerIntegerInputConversions(
            final MemoryStack stack,
            final long compiler,
            final Map<String, GpuFormat> attributeFormats
    ) throws ShaderCompileException {
        if (attributeFormats.isEmpty()) {
            return;
        }

        PointerBuffer pResources = stack.mallocPointer(1);
        checkSpvc(Spvc.spvc_compiler_create_shader_resources(compiler, pResources), "spvc_compiler_create_shader_resources");

        PointerBuffer pList = stack.mallocPointer(1);
        PointerBuffer pCount = stack.mallocPointer(1);
        checkSpvc(Spvc.spvc_resources_get_resource_list_for_type(pResources.get(0), Spvc.SPVC_RESOURCE_TYPE_STAGE_INPUT, pList, pCount), "spvc_resources_get_resource_list_for_type(STAGE_INPUT)");
        int count = (int) pCount.get(0);
        if (count == 0) {
            return;
        }

        SpvcReflectedResource.Buffer list = SpvcReflectedResource.create(pList.get(0), count);
        for (int i = 0; i < count; i++) {
            SpvcReflectedResource input = list.get(i);
            GpuFormat format = attributeFormats.get(input.nameString());
            if (format == null || !format.name().endsWith("_UINT")) {
                continue;
            }
            int width = format.name().contains("8") ? Spvc.SPVC_MSL_SHADER_VARIABLE_FORMAT_UINT8
                    : format.name().contains("16") ? Spvc.SPVC_MSL_SHADER_VARIABLE_FORMAT_UINT16
                      : Spvc.SPVC_MSL_SHADER_VARIABLE_FORMAT_OTHER;
            if (width == Spvc.SPVC_MSL_SHADER_VARIABLE_FORMAT_OTHER) {
                continue;
            }

            long typeHandle = Spvc.spvc_compiler_get_type_handle(compiler, input.type_id());
            int baseType = Spvc.spvc_type_get_basetype(typeHandle);
            if (baseType != Spvc.SPVC_BASETYPE_INT8 && baseType != Spvc.SPVC_BASETYPE_INT16
                    && baseType != Spvc.SPVC_BASETYPE_INT32 && baseType != Spvc.SPVC_BASETYPE_INT64) {
                continue;
            }

            SpvcMslShaderInterfaceVar2 var = SpvcMslShaderInterfaceVar2.malloc(stack);
            Spvc.spvc_msl_shader_interface_var_init_2(var);
            var.location(Spvc.spvc_compiler_get_decoration(compiler, input.id(), Spv.SpvDecorationLocation));
            var.vecsize(Spvc.spvc_type_get_vector_size(typeHandle));
            var.format(width);
            var.rate(Spvc.SPVC_MSL_SHADER_VARIABLE_RATE_PER_VERTEX);
            checkSpvc(Spvc.spvc_compiler_msl_add_shader_input_2(compiler, var), "spvc_compiler_msl_add_shader_input_2");
        }
    }

    private static MslShader spirvToMsl(
            final ByteBuffer spirvBytes,
            final int pushConstantBinding,
            final Map<String, GpuFormat> attributeFormats
    ) throws ShaderCompileException {
        return spirvToMsl(spirvBytes, pushConstantBinding, attributeFormats, Map.of(), List.of());
    }

    private static MslShader spirvToMsl(
            final ByteBuffer spirvBytes,
            final int pushConstantBinding,
            final Map<String, GpuFormat> attributeFormats,
            final Map<String, Integer> fragmentOutputLocations,
            final List<MetalCompiledRenderPipeline.ResourceBinding> nativeBindings
    ) throws ShaderCompileException {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer spirvWords = spirvBytes.asIntBuffer();

            PointerBuffer pContext = stack.mallocPointer(1);
            checkSpvc(Spvc.spvc_context_create(pContext), "spvc_context_create");
            long context = pContext.get(0);
            try {
                PointerBuffer pIr = stack.mallocPointer(1);
                checkSpvc(Spvc.spvc_context_parse_spirv(context, spirvWords, spirvWords.remaining(), pIr), "spvc_context_parse_spirv");

                PointerBuffer pCompiler = stack.mallocPointer(1);
                checkSpvc(
                        Spvc.spvc_context_create_compiler(context, Spvc.SPVC_BACKEND_MSL, pIr.get(0), Spvc.SPVC_CAPTURE_MODE_COPY, pCompiler),
                        "spvc_context_create_compiler"
                );
                long compiler = pCompiler.get(0);

                PointerBuffer pOptions = stack.mallocPointer(1);
                checkSpvc(Spvc.spvc_compiler_create_compiler_options(compiler, pOptions), "spvc_compiler_create_compiler_options");
                long options = pOptions.get(0);
                checkSpvc(
                        Spvc.spvc_compiler_options_set_uint(options, Spvc.SPVC_COMPILER_OPTION_MSL_PLATFORM, Spvc.SPVC_MSL_PLATFORM_MACOS),
                        "spvc_compiler_options_set_uint(MSL_PLATFORM)"
                );
                checkSpvc(
                        Spvc.spvc_compiler_options_set_uint(options, Spvc.SPVC_COMPILER_OPTION_MSL_VERSION, MSL_VERSION_4_0),
                        "spvc_compiler_options_set_uint(MSL_VERSION)"
                );
                checkSpvc(
                        Spvc.spvc_compiler_options_set_bool(options, Spvc.SPVC_COMPILER_OPTION_MSL_ENABLE_DECORATION_BINDING, true),
                        "spvc_compiler_options_set_bool(MSL_ENABLE_DECORATION_BINDING)"
                );
                checkSpvc(
                        Spvc.spvc_compiler_options_set_bool(options, Spvc.SPVC_COMPILER_OPTION_MSL_TEXTURE_BUFFER_NATIVE, true),
                        "spvc_compiler_options_set_bool(MSL_TEXTURE_BUFFER_NATIVE)"
                );
                checkSpvc(
                        Spvc.spvc_compiler_options_set_bool(options, Spvc.SPVC_COMPILER_OPTION_FLIP_VERTEX_Y, true),
                        "spvc_compiler_options_set_bool(FLIP_VERTEX_Y)"
                );
                checkSpvc(Spvc.spvc_compiler_install_compiler_options(compiler, options), "spvc_compiler_install_compiler_options");

                registerIntegerInputConversions(stack, compiler, attributeFormats);
                bindFragmentOutputLocations(stack, compiler, fragmentOutputLocations);

                PointerBuffer pActiveSet = stack.mallocPointer(1);
                checkSpvc(Spvc.spvc_compiler_get_active_interface_variables(compiler, pActiveSet), "spvc_compiler_get_active_interface_variables");
                long activeSet = pActiveSet.get(0);
                checkSpvc(Spvc.spvc_compiler_set_enabled_interface_variables(compiler, activeSet), "spvc_compiler_set_enabled_interface_variables");

                Set<String> activeResources = collectActiveResourceNames(stack, compiler, activeSet);

                PointerBuffer pResources = stack.mallocPointer(1);
                checkSpvc(Spvc.spvc_compiler_create_shader_resources(compiler, pResources), "spvc_compiler_create_shader_resources");
                long resources = pResources.get(0);
                if (!nativeBindings.isEmpty()) {
                    bindNativeTerrainResources(stack, compiler, resources, nativeBindings);
                }

                PointerBuffer pList = stack.mallocPointer(1);
                PointerBuffer pCount = stack.mallocPointer(1);
                checkSpvc(Spvc.spvc_resources_get_resource_list_for_type(resources, Spvc.SPVC_RESOURCE_TYPE_PUSH_CONSTANT, pList, pCount), "spvc_resources_get_resource_list_for_type");
                boolean hasPushConstants = pCount.get(0) > 0;
                if (hasPushConstants) {
                    SpvcReflectedResource.Buffer list = SpvcReflectedResource.create(pList.get(0), 1);
                    Spvc.spvc_compiler_set_decoration(compiler, list.get(0).id(), Spv.SpvDecorationBinding, pushConstantBinding);
                }

                PointerBuffer pSource = stack.mallocPointer(1);
                checkSpvc(Spvc.spvc_compiler_compile(compiler, pSource), "spvc_compiler_compile");
                return new MslShader(MemoryUtil.memUTF8(pSource.get(0)), hasPushConstants, activeResources);
            } finally {
                Spvc.spvc_context_destroy(context);
            }
        }
    }

    static String compileSparseSolidCompute(final String glsl) throws ShaderCompileException {
        long compiler = Shaderc.shaderc_compiler_initialize();
        if (compiler == 0) {
            throw new ShaderCompileException("Could not initialize shaderc");
        }
        // Shaderc's CharSequence overload copies the entire shader to LWJGL's small thread stack.
        ByteBuffer source = MemoryUtil.memUTF8(glsl, false);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long result = Shaderc.shaderc_compile_into_spv(compiler, source, Shaderc.shaderc_compute_shader,
                    stack.UTF8("sparse-solid.comp"), stack.UTF8("main"), 0);
            if (result == 0) {
                throw new ShaderCompileException("No sparse SOLID SPIR-V");
            }
            try {
                if (Shaderc.shaderc_result_get_compilation_status(result)
                        != Shaderc.shaderc_compilation_status_success) {
                    throw new ShaderCompileException(Shaderc.shaderc_result_get_error_message(result));
                }
                return spirvToMsl(Objects.requireNonNull(Shaderc.shaderc_result_get_bytes(result)),
                        0, Map.of()).source();
            } finally {
                Shaderc.shaderc_result_release(result);
            }
        } finally {
            MemoryUtil.memFree(source);
            Shaderc.shaderc_compiler_release(compiler);
        }
    }

    record MslShader(String source, boolean hasPushConstants, Set<String> activeResources) {
    }

    /**
     * Mojang's intermediary compiler compacts fragment outputs by reflected order, even when the
     * patched GLSL declares explicit locations. Re-apply the L8 MRT locations to the copied
     * SPIR-V before MSL emission so scene color remains color(0) and the scalar R8 mask color(1).
     */
    private static void bindFragmentOutputLocations(
            final MemoryStack stack,
            final long compiler,
            final Map<String, Integer> locations
    ) throws ShaderCompileException {
        if (locations.isEmpty()) {
            return;
        }
        if (new HashSet<>(locations.values()).size() != locations.size()
                || locations.values().stream().anyMatch(location -> location < 0)) {
            throw new ShaderCompileException("fragment output locations are invalid: " + locations);
        }

        PointerBuffer pResources = stack.mallocPointer(1);
        checkSpvc(
                Spvc.spvc_compiler_create_shader_resources(compiler, pResources),
                "spvc_compiler_create_shader_resources(fragment outputs)"
        );
        PointerBuffer pList = stack.mallocPointer(1);
        PointerBuffer pCount = stack.mallocPointer(1);
        checkSpvc(
                Spvc.spvc_resources_get_resource_list_for_type(
                        pResources.get(0),
                        Spvc.SPVC_RESOURCE_TYPE_STAGE_OUTPUT,
                        pList,
                        pCount
                ),
                "spvc_resources_get_resource_list_for_type(STAGE_OUTPUT)"
        );
        int count = (int) pCount.get(0);
        if (count != locations.size()) {
            throw new ShaderCompileException(
                    "fragment output count changed: expected=" + locations.size() + ", actual=" + count
            );
        }

        Set<String> rebound = new HashSet<>();
        SpvcReflectedResource.Buffer outputs = SpvcReflectedResource.create(pList.get(0), count);
        for (int index = 0; index < count; index++) {
            SpvcReflectedResource output = outputs.get(index);
            Integer location = locations.get(output.nameString());
            if (location == null || !rebound.add(output.nameString())) {
                throw new ShaderCompileException(
                        "fragment output is not part of the canonical L8 MRT: " + output.nameString()
                );
            }
            Spvc.spvc_compiler_set_decoration(
                    compiler,
                    output.id(),
                    Spv.SpvDecorationLocation,
                    location
            );
        }
        if (!rebound.equals(locations.keySet())) {
            throw new ShaderCompileException(
                    "fragment output names changed: expected=" + locations.keySet() + ", actual=" + rebound
            );
        }
    }

    private static void validateSparseSolidMissOutputs(final String source, Map<String, Integer> locations) {
        locations.forEach((name, location) -> {
            String attribute = "[[color(" + location + ")]]";
            String type = location == 5 ? "float2" : "float4";
            if (!source.contains(type + " " + name + " " + attribute + ";")
                    || countOccurrences(source, attribute) != 1) {
                throw new IllegalStateException("Sparse SOLID miss MSL output is not canonical: " + name);
            }
        });
    }

    private static void validateL8ReactiveMslOutputs(final String source) {
        boolean color = source.contains("float4 fragColor [[color(0)]];");
        boolean reactive = source.contains("float metallumL8ReactiveMask [[color(1)]];");
        if (!color || !reactive
                || countOccurrences(source, "[[color(0)]]") != 1
                || countOccurrences(source, "[[color(1)]]") != 1) {
            throw new IllegalStateException("L8 reactive MSL output locations are not canonical");
        }
    }

    private static void validateL6TemporalMslOutputs(final String source) {
        boolean color = source.contains("float4 fragColor [[color(0)]];");
        boolean history = source.contains("float4 " + L6TemporalShaderPatcher.HISTORY_OUTPUT
                + " [[color(1)]];");
        if (!color || !history
                || countOccurrences(source, "[[color(0)]]") != 1
                || countOccurrences(source, "[[color(1)]]") != 1) {
            throw new IllegalStateException("L6 temporal MSL output locations are not canonical");
        }
    }

    private static void bindNativeTerrainResources(
            final MemoryStack stack, final long compiler, final long resources,
            final List<MetalCompiledRenderPipeline.ResourceBinding> bindings
    ) throws ShaderCompileException {
        PointerBuffer list = stack.mallocPointer(1);
        PointerBuffer count = stack.mallocPointer(1);
        for (int type : new int[]{Spvc.SPVC_RESOURCE_TYPE_UNIFORM_BUFFER, Spvc.SPVC_RESOURCE_TYPE_SAMPLED_IMAGE}) {
            checkSpvc(Spvc.spvc_resources_get_resource_list_for_type(resources, type, list, count),
                    "reflecting native terrain resources");
            int size = (int) count.get(0);
            if (size == 0) continue;
            var reflected = SpvcReflectedResource.create(list.get(0), size);
            for (int index = 0; index < size; index++) {
                var resource = reflected.get(index);
                for (var binding : bindings) {
                    if (binding.name().equals(resource.nameString())) {
                        Spvc.spvc_compiler_set_decoration(compiler, resource.id(), Spv.SpvDecorationBinding,
                                binding.bindingIndex());
                        break;
                    }
                }
            }
        }
    }

    private static Set<String> collectActiveResourceNames(final MemoryStack stack, final long compiler, final long activeSet) throws ShaderCompileException {
        PointerBuffer pResources = stack.mallocPointer(1);
        checkSpvc(
                Spvc.spvc_compiler_create_shader_resources_for_active_variables(compiler, pResources, activeSet),
                "spvc_compiler_create_shader_resources_for_active_variables"
        );
        long resources = pResources.get(0);

        Set<String> names = new HashSet<>();
        collectResourceNames(stack, resources, Spvc.SPVC_RESOURCE_TYPE_UNIFORM_BUFFER, names);
        collectResourceNames(stack, resources, Spvc.SPVC_RESOURCE_TYPE_SAMPLED_IMAGE, names);
        collectResourceNames(stack, resources, Spvc.SPVC_RESOURCE_TYPE_SEPARATE_IMAGE, names);
        collectResourceNames(stack, resources, Spvc.SPVC_RESOURCE_TYPE_SEPARATE_SAMPLERS, names);
        return names;
    }

    private static void collectResourceNames(
            final MemoryStack stack,
            final long resources,
            final int resourceType,
            final Set<String> out
    ) throws ShaderCompileException {
        PointerBuffer pList = stack.mallocPointer(1);
        PointerBuffer pCount = stack.mallocPointer(1);
        checkSpvc(Spvc.spvc_resources_get_resource_list_for_type(resources, resourceType, pList, pCount), "spvc_resources_get_resource_list_for_type");
        int count = (int) pCount.get(0);
        if (count == 0) {
            return;
        }
        SpvcReflectedResource.Buffer list = SpvcReflectedResource.create(pList.get(0), count);
        for (int i = 0; i < count; i++) {
            out.add(list.get(i).nameString());
        }
    }

    private static void checkSpvc(final int result, final String stage) throws ShaderCompileException {
        if (result != Spvc.SPVC_SUCCESS) {
            throw new ShaderCompileException("SPIRV-Cross error at " + stage + ": " + result);
        }
    }
}
