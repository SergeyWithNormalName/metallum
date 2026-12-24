package com.metallum.mixin.render;

import com.metallum.client.material.labpbr.ThinSssSpriteIndex;
import net.minecraft.client.GameLoadCookie;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.CompletableFuture;

/** Invalidates SSS model/tag snapshots at generation boundaries and republishes after reload. */
@Mixin(Minecraft.class)
abstract class MinecraftThinSssLifecycleMixin {
    @Inject(method = "reloadResourcePacks()Ljava/util/concurrent/CompletableFuture;", at = @At("HEAD"))
    private void metallum$invalidateThinSssBeforeReload(
            CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        ThinSssSpriteIndex.beginResourceReload();
    }

    @Inject(method = "onResourceLoadFinished", at = @At("TAIL"))
    private void metallum$publishThinSssAfterReload(GameLoadCookie cookie, CallbackInfo ci) {
        Minecraft minecraft = (Minecraft) (Object) this;
        ThinSssSpriteIndex.modelsReloadFinished(minecraft.getModelManager().getBlockStateModelSet());
    }

    @Inject(method = "setLevel(Lnet/minecraft/client/multiplayer/ClientLevel;)V", at = @At("TAIL"))
    private void metallum$clearThinSssTagSnapshotOnDisconnect(ClientLevel level, CallbackInfo ci) {
        Minecraft minecraft = (Minecraft) (Object) this;
        if (level == null) {
            ThinSssSpriteIndex.clientDisconnected();
            com.metallum.client.renderer.style.VisualStyleRuntime.resetContextBlender();
        } else if (minecraft.getSingleplayerServer() != null) {
            // Integrated servers share the current registry tags with the client. Level install
            // is the readiness signal for local worlds that do not dispatch a tag-update packet.
            ThinSssSpriteIndex.localServerTagsAvailable();
        }
    }
}
