package com.metallum.mixin.lighting;

import com.metallum.client.lighting.reflection.geometry.ChestReflectionSources;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionScene;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.LidBlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Actual client owner additions/removals invalidate empty/static source receipts immediately. */
@Mixin(LevelChunk.class)
public abstract class ChestReflectionChunkMixin {
    @Inject(method="setBlockEntity",at=@At("TAIL"))
    private void metallum$chestAdded(BlockEntity entity,CallbackInfo ci) {
        if(entity instanceof LidBlockEntity)metallum$invalidate(entity.getBlockPos());
    }
    @Inject(method="removeBlockEntity",at=@At("HEAD"))
    private void metallum$chestRemoved(BlockPos pos,CallbackInfo ci) {
        BlockEntity entity=((LevelChunk)(Object)this).getBlockEntities().get(pos);
        if(entity instanceof LidBlockEntity)metallum$invalidate(pos);
    }
    private void metallum$invalidate(BlockPos pos) {
        if(((LevelChunk)(Object)this).getLevel() instanceof ClientLevel level) {
            GeometryReflectionScene.global().invalidateChest(level,SectionPos.asLong(pos));
            ChestReflectionSources.invalidateIfInitialized(level,pos);
        }
    }
}
