package com.metallum.mixin.lighting;

import com.metallum.client.lighting.reflection.geometry.ChestReflectionSources;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionScene;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Binds reflection pages to the lifetime of an existing client column. */
@Mixin(ClientLevel.class)
abstract class GeometryReflectionColumnMixin {
    @Inject(method = "unload", at = @At("HEAD"))
    private void metallum$geometryUnload(LevelChunk chunk, CallbackInfo ci) {
        GeometryReflectionScene.global().unloadColumn(this, chunk.getPos().x(), chunk.getPos().z());
        ChestReflectionSources.invalidateColumnIfInitialized((ClientLevel)(Object)this, chunk.getPos().x(), chunk.getPos().z());
    }
    @Inject(method = "onChunkLoaded", at = @At("HEAD"))
    private void metallum$geometryColumnLoaded(ChunkPos pos, CallbackInfo ci) {
        GeometryReflectionScene.global().loadedColumn(this, pos.x(), pos.z());
        ChestReflectionSources.invalidateColumnIfInitialized((ClientLevel)(Object)this, pos.x(), pos.z());
    }
}
