package com.metallum.client.compat.sodium;

import com.metallum.Metallum;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.renderer.terrain.TerrainBackendBridge;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.textures.GpuSampler;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkMeshFormats;
import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import net.caffeinemc.mods.sodium.client.util.FogParameters;
import net.fabricmc.loader.api.FabricLoader;

/** Warms terrain pipelines during shader reload using Sodium's exact program cache. */
public final class SodiumLoadingPreflight implements TerrainBackendBridge {

    private static boolean isEnabled() {
        return Boolean.parseBoolean(System.getProperty("metallum.lab.preflightSodiumOnReload", "true"));
    }

    @Override
    public boolean usesCompactPositionCarrier() {
        return true;
    }

    @Override
    public void finishReflectionCapture() {
        SodiumReflectionReceiverLists.release();
    }

    @Override
    public boolean usesNativeAdvancedTerrainSources() {
        return isEnabled() && supportsInstalledSodium(installedSodiumVersion())
                && MetalDevice.canPrewarmNativeTerrain();
    }

    @Override
    public boolean preflight(final MetalDevice device) {
        String sodiumVersion = installedSodiumVersion();
        if (!isEnabled() || !supportsInstalledSodium(sodiumVersion)) {
            return false;
        }
        long startedNanos = System.nanoTime();
        try {
            Metallum.LOGGER.info("METALLUM_SODIUM_LOADING_PREFLIGHT start sodium={}", sodiumVersion);
            ProgramFactory factory = new ProgramFactory();
            int nativePasses = device.prewarmTerrain(pass -> factory.program(switch (pass) {
                case SOLID -> DefaultTerrainRenderPasses.SOLID;
                case CUTOUT -> DefaultTerrainRenderPasses.CUTOUT;
                case TRANSLUCENT -> DefaultTerrainRenderPasses.TRANSLUCENT;
            }));
            Metallum.LOGGER.info(
                    "METALLUM_SODIUM_LOADING_PREFLIGHT complete terrain_passes={} elapsed_ms={} native_terrain_passes={}",
                    DefaultTerrainRenderPasses.ALL.length, (System.nanoTime() - startedNanos) / 1_000_000.0,
                    nativePasses);
            return nativePasses == 3 && nativePasses == DefaultTerrainRenderPasses.ALL.length;
        } catch (RuntimeException | LinkageError failure) {
            Metallum.LOGGER.warn("METALLUM_SODIUM_LOADING_PREFLIGHT failed", failure);
            return false;
        }
    }

    private static String installedSodiumVersion() {
        return FabricLoader.getInstance().getModContainer("sodium")
                .map(container -> container.getMetadata().getVersion().getFriendlyString()).orElse("");
    }

    private static boolean supportsInstalledSodium(final String version) {
        return "0.9.1+mc26.2".equals(version)
                && !SodiumLightSidecar.isConfigured();
    }

    /** Creates shared pipeline descriptions without constructing a renderer or issuing draws. */
    private static final class ProgramFactory extends ShaderChunkRenderer {
        ProgramFactory() {
            super(ChunkMeshFormats.getCurrent());
        }

        RenderPipeline program(final TerrainRenderPass pass) {
            return compileProgram(pass);
        }

        @Override
        public void render(final ChunkRenderMatrices matrices, final ChunkRenderListIterable lists,
                final TerrainRenderPass pass, final CameraTransform camera, final FogParameters fog,
                final boolean sorting, final GpuSampler sampler,
                final GpuBufferSlice globals, final GpuBuffer sectionTimeInfo) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void rotate() {
            throw new UnsupportedOperationException();
        }
    }
}
