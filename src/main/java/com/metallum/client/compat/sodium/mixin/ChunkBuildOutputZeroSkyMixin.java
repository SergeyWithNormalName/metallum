package com.metallum.client.compat.sodium.mixin;

import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime;
import com.metallum.client.compat.sodium.SodiumZeroSkyMesh;
import com.metallum.client.compat.sodium.SodiumWaterCensus;
import com.metallum.client.compat.sodium.SodiumZeroSkyOutputAccess;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.data.BuiltSectionMeshParts;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = ChunkBuildOutput.class, remap = false)
abstract class ChunkBuildOutputZeroSkyMixin implements SodiumZeroSkyOutputAccess {
    @Unique private int metallum$zeroSkyMask;
    @Unique private int metallum$reflectionReceivers = SodiumWaterCensus.UNKNOWN_PASSES;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void metallum$classifyCompletedMeshes(final CallbackInfo ci) {
        ChunkBuildOutput output = (ChunkBuildOutput) (Object) this;
        int mask = 0;
        try {
            int receivers = 0;
            TerrainRenderPass[] passes = DefaultTerrainRenderPasses.ALL;
            for (int i = 0; i < passes.length && i < Integer.SIZE / SodiumWaterCensus.BITS_PER_PASS; i++) {
                BuiltSectionMeshParts mesh = output.getMesh(passes[i]);
                if (mesh == null) continue;
                boolean translucent = passes[i] == DefaultTerrainRenderPasses.TRANSLUCENT;
                receivers |= translucent || GeometryReflectionRuntime.receiverCensusEnabled()
                        ? SodiumWaterCensus.classifyPass(mesh.getVertexData().getDirectBuffer(), translucent, i)
                        : (SodiumWaterCensus.OPAQUE | SodiumWaterCensus.WETTABLE) << (i * SodiumWaterCensus.BITS_PER_PASS);
                if (SodiumZeroSkyMesh.isProvenZeroSky(mesh.getVertexData().getDirectBuffer())) {
                    mask |= 1 << i;
                }
            }
            this.metallum$reflectionReceivers = receivers;
        } catch (RuntimeException ignored) {
            this.metallum$reflectionReceivers = SodiumWaterCensus.UNKNOWN_PASSES;
            mask = 0;
        }
        this.metallum$zeroSkyMask = mask;
    }

    @Override public int metallum$zeroSkyPassMask() { return this.metallum$zeroSkyMask; }
    @Override public int metallum$reflectionReceivers() { return this.metallum$reflectionReceivers; }
}
