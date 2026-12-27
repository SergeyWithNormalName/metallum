package com.metallum.client.metal.render;

import com.metallum.client.material.labpbr.ThinSssConfig;
import com.metallum.client.material.labpbr.ThinSssMode;
import com.metallum.client.gi.live.GiLiveRuntime;
import com.metallum.client.gi.receiver.GiReceiverRuntime;
import com.metallum.client.hdr.HdrShaderFlavor;
import com.metallum.client.lighting.reflection.VertexReflectionExperiment;
import com.metallum.client.lighting.reflection.WaterReflectionConfig;
import com.metallum.client.lighting.reflection.WaterReflectionMode;
import com.metallum.client.lighting.reflection.geometry.GeometryWaterRefractionShader;
import com.metallum.client.lighting.shader.AdvancedDirectLightingShaderPatcher;
import com.metallum.client.lighting.shader.GlassOpticsShader;
import com.metallum.client.lighting.shader.L6TemporalShadowExperiment;
import com.metallum.client.lighting.water.WaterStarReflection;
import com.metallum.client.metal.render.bridge.SignedMetalLabNative;
import com.metallum.client.compat.sodium.SodiumLightSidecar;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import org.jspecify.annotations.Nullable;

import java.util.List;

import static com.metallum.client.metal.render.MetalCompiledRenderPipeline.ResourceKind.*;
import static com.metallum.client.metal.render.MetalCompiledRenderPipeline.*;

final class NativeTerrainRaster {
    private static final boolean OPAQUE_ENABLED =
            Boolean.parseBoolean(System.getProperty("metallum.nativeTerrain.opaqueProbe", "true"));
    private static final boolean TRANSLUCENT_ENABLED =
            Boolean.parseBoolean(System.getProperty("metallum.nativeTerrain.translucentProbe", "true"));
    private static final boolean SHADOW_ENABLED =
            Boolean.parseBoolean(System.getProperty("metallum.nativeTerrain.shadowProbe", "true"));

    private static final int REFLECTION_OFF = 0;
    private static final int REFLECTION_HYBRID = 3;

    private static final int LIGHT_SIDECAR = 1;
    private static final int RAW_BLOCK_LIGHT = 1 << 1;
    private static final int GI_DYNAMIC = 1 << 2;
    private static final int AMBIENT_ONLY = 1 << 3;
    private static final int HALF_DIFFUSE = 1 << 5;
    private static final int SPARSE = 1 << 6;
    private static final int TILE_LOCAL_LIGHTING = 1 << 25;
    private static final int LAB_PBR = 1 << 7;
    private static final int THIN_SSS = 1 << 8;
    private static final int THIN_SSS_SUN_ONLY = 1 << 9;
    private static final int REACTIVE = 1 << 10;
    private static final int ZERO_SKY = 1 << 11;
    private static final int CAPTURE = 1 << 12;
    private static final int TWO_CASCADES = 1 << 13;
    private static final int SINGLE_SUN_COMPARE = 1 << 14;
    private static final int HYBRID_CONDUCTOR_BODY = 1 << 15;
    private static final int WATER_STARS = 1 << 16;
    private static final int WATER_TEXTURE_WARP = 1 << 17;
    private static final int WATER_REFRACTION = 1 << 18;
    private static final int VANILLA_VERTEX = 1 << 19;

    private static final List<ResourceBinding> SODIUM_RESOURCES = List.of(
            new ResourceBinding(UNIFORM_BUFFER, "u_Globals", 0, STAGE_ALL, null),
            new ResourceBinding(SAMPLED_IMAGE, "u_BlockTex", 1, STAGE_FRAGMENT, null),
            new ResourceBinding(SAMPLED_IMAGE, "u_LightTex", 2, STAGE_VERTEX, null),
            new ResourceBinding(TEXEL_BUFFER, "u_SectionTimeInfo", 3, STAGE_VERTEX, GpuFormat.R32_SINT),
            new ResourceBinding(UNIFORM_BUFFER, "push_constants", 4, STAGE_VERTEX, null)
    );

    private static final List<ResourceBinding> VANILLA_RESOURCES = List.of(
            new ResourceBinding(SAMPLED_IMAGE, "Sampler0", 1, STAGE_FRAGMENT, null),
            new ResourceBinding(SAMPLED_IMAGE, "Sampler2", 2, STAGE_VERTEX, null),
            new ResourceBinding(UNIFORM_BUFFER, "Globals", 5, STAGE_ALL, null),
            new ResourceBinding(UNIFORM_BUFFER, "Projection", 6, STAGE_VERTEX, null),
            new ResourceBinding(UNIFORM_BUFFER, "Fog", 9, STAGE_FRAGMENT, null),
            new ResourceBinding(UNIFORM_BUFFER, "ChunkSection", 10, STAGE_ALL, null)
    );

    static boolean isVanillaTerrain(final RenderPipeline pipeline) {
        if (pass(pipeline) < 0 || !pipeline.getLocation().getNamespace().equals("minecraft")) {
            return false;
        }
        var terrain = net.minecraft.resources.Identifier.withDefaultNamespace("core/terrain");
        return terrain.equals(pipeline.getVertexShader()) && terrain.equals(pipeline.getFragmentShader());
    }

    static boolean isNativeTerrainPipeline(final RenderPipeline pipeline) {
        return isVanillaTerrain(pipeline) || MetalCrossShaderCompiler.isSodiumReflectionTerrainPipeline(pipeline);
    }

    private static int shadowFeatures(int layout, int pass, MetalDevice device) {
        if (pass != 1 || !device.terrainThinSss()) return layout;
        return layout | THIN_SSS | (device.terrainAuthoredLabPbr() ? LAB_PBR : 0);
    }

    static int pass(final RenderPipeline pipeline) {
        return switch (pipeline.getLocation().getPath()) {
            case "pipeline/solid_terrain" -> 0;
            case "pipeline/cutout_terrain" -> 1;
            case "pipeline/translucent_terrain" -> 2;
            default -> -1;
        };
    }

    // Bits 20–23 are reserved for the RenderPearl and packed vanilla terrain ports.
    static final int WATER_ONLY = 1 << 24;
    static final String TRANSLUCENT_DUAL = "terrain_fragment_translucent_dual";
    static final String TRANSLUCENT_REACTIVE = "terrain_fragment_translucent_reactive";

    private NativeTerrainRaster() {}

    static boolean supportsCompleteRaster() {
        return OPAQUE_ENABLED && TRANSLUCENT_ENABLED;
    }

    static boolean coversAdvancedTerrainSources() {
        if (!supportsCompleteRaster() || !SHADOW_ENABLED || !usesStandardVertexLayout()) {
            return false;
        }
        WaterReflectionMode mode = WaterReflectionConfig.getActiveMode();
        return mode == WaterReflectionMode.OFF || mode == WaterReflectionMode.HYBRID;
    }

    static boolean usesSparseEvaluator() {
        return Boolean.parseBoolean(System.getProperty("metallum.nativeTerrain.sparseEvaluator",
                Boolean.toString(OPAQUE_ENABLED && usesStandardVertexLayout())));
    }

    private static boolean usesStandardVertexLayout() {
        return !VertexReflectionExperiment.isLayoutEnabled() && !SignedMetalLabNative.requested()
                && !L6TemporalShadowExperiment.enabled()
                && (!GiReceiverRuntime.isRequested() || GiLiveRuntime.isRequested());
    }

    static GlassOpticsShader.BlendMode blendMode(final String fragmentEntry) {
        return switch (fragmentEntry) {
            case TRANSLUCENT_DUAL -> GlassOpticsShader.BlendMode.DUAL_SOURCE;
            case TRANSLUCENT_REACTIVE -> GlassOpticsShader.BlendMode.PROGRAMMABLE;
            default -> GlassOpticsShader.BlendMode.DEFAULT;
        };
    }

    record Specialization(int features, int pass, int reflectionMode) {
        boolean usesThinSss() {
            return (features & THIN_SSS) != 0;
        }

        boolean usesLightSidecar() {
            return (features & LIGHT_SIDECAR) != 0;
        }
    }

    @Nullable
    static ShaderVariantSource probe(final MetalDevice device, final RenderPipeline pipeline,
                                     final HdrShaderFlavor flavor) {
        boolean vanilla = isVanillaTerrain(pipeline);
        if ((!OPAQUE_ENABLED && !TRANSLUCENT_ENABLED && !SHADOW_ENABLED)
                || (!vanilla && (!MetalCrossShaderCompiler.isSodiumReflectionTerrainPipeline(pipeline)
                    || !pipeline.getShaderDefines().flags().contains("USE_VERTEX_COMPRESSION")))
                || WaterReducedReflectionRenderer.isGeometryCapturePipeline(pipeline)
                || !usesStandardVertexLayout()) {
            return null;
        }
        int pass = pass(pipeline);
        String vertexEntry = vanilla ? "terrain_vertex_vanilla" : "terrain_vertex_sodium";
        List<ResourceBinding> bindings = vanilla ? VANILLA_RESOURCES : SODIUM_RESOURCES;
        int layoutFeatures = vanilla ? VANILLA_VERTEX : 0;

        boolean translucent = pass == 2;
        boolean hiZReceiver = WaterReducedReflectionRenderer.isHiZReceiverPipeline(pipeline);
        if (flavor == HdrShaderFlavor.SUN_SHADOW && SHADOW_ENABLED && !translucent) {
            return new ShaderVariantSource("", "",
                    vanilla ? "terrain_shadow_vertex_vanilla" : "terrain_shadow_vertex_sodium",
                    "terrain_shadow_fragment", bindings, false, SignedMetalLabWriterKind.NONE,
                    new Specialization(shadowFeatures(layoutFeatures, pass, device), pass, REFLECTION_OFF));
        }
        if (translucent ? !TRANSLUCENT_ENABLED : !OPAQUE_ENABLED) return null;
        if (hiZReceiver && !translucent && !vanilla) return null;

        boolean ambient = flavor == HdrShaderFlavor.METALLUM_ADVANCED_AMBIENT_ONLY
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY;
        boolean reactive = flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE
                || flavor == HdrShaderFlavor.METALLUM_ADVANCED_REACTIVE_AMBIENT_ONLY;
        boolean zeroSky = flavor == HdrShaderFlavor.METALLUM_ADVANCED_ZERO_SKY;
        if (flavor != HdrShaderFlavor.METALLUM_ADVANCED && !ambient && !reactive && !zeroSky) {
            return null;
        }
        boolean hybrid = device.terrainHybridReflections();
        if (translucent && !hiZReceiver && (!usesStraightAlphaBlend(pipeline)
                || (!hybrid && !WaterReflectionConfig.isOff()))) {
            return null;
        }
        if (hiZReceiver) {
            return new ShaderVariantSource("", "", vertexEntry,
                    translucent ? "terrain_fragment_hiz_water" : "terrain_fragment_hiz_opaque",
                    bindings, false, SignedMetalLabWriterKind.NONE,
                    new Specialization(layoutFeatures, pass, REFLECTION_HYBRID));
        }
        boolean capture = HalfDiffuseRenderer.isCapture(pipeline);
        boolean consumer = HalfDiffuseRenderer.isConsumer(pipeline);
        boolean sparse = pipeline.getShaderDefines().flags().contains(SparseSolidMissCapture.DEFINE)
                || SparseSolidMissCapture.erase(pipeline);
        int features = RAW_BLOCK_LIGHT | layoutFeatures;
        if (!vanilla && !capture && !consumer && SodiumLightSidecar.isRuntimeActive()
                && SodiumLightSidecarMslPatcher.isTarget(pipeline)) {
            features |= LIGHT_SIDECAR;
        }
        if (GiReceiverRuntime.isRequested() && GiLiveRuntime.isRequested()) features |= GI_DYNAMIC;
        if (ambient) features |= AMBIENT_ONLY;
        if (capture || (consumer && !HalfDiffuseRenderer.isTileDirect(pipeline))) features |= HALF_DIFFUSE;
        if (sparse) {
            features |= SPARSE;
            if (SparseSolidMissCapture.TILED) features |= TILE_LOCAL_LIGHTING;
        }
        if (device.terrainAuthoredLabPbr()) features |= LAB_PBR;
        if (!ambient && device.terrainThinSss()) {
            features |= THIN_SSS;
            if (ThinSssConfig.activeMode() == ThinSssMode.SUN) features |= THIN_SSS_SUN_ONLY;
        }
        if (reactive) features |= REACTIVE;
        if (zeroSky) features |= ZERO_SKY;
        if (capture) features |= CAPTURE;
        if (device.usesTwoCascadeTerrainPso(pipeline)) features |= TWO_CASCADES;
        if (device.terrainUsesSingleSunCompare()) features |= SINGLE_SUN_COMPARE;
        if (hybrid) features |= HYBRID_CONDUCTOR_BODY;

        String fragment = "terrain_fragment_opaque";
        if (translucent) {
            fragment = reactive ? TRANSLUCENT_REACTIVE : TRANSLUCENT_DUAL;
            if (!ambient && WaterStarReflection.enabled()) features |= WATER_STARS;
            if (AdvancedDirectLightingShaderPatcher.waterTextureWarpEnabled()) features |= WATER_TEXTURE_WARP;
            if (GeometryWaterRefractionShader.transmissionEnabled()) features |= WATER_REFRACTION;
        }
        return new ShaderVariantSource("", "", vertexEntry, fragment, bindings,
                reactive, SignedMetalLabWriterKind.NONE, new Specialization(features, pass, hybrid ? REFLECTION_HYBRID : REFLECTION_OFF));
    }
}
