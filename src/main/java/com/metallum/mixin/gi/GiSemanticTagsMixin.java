package com.metallum.mixin.gi;

import com.metallum.Metallum;
import com.metallum.client.gi.capture.GiSemanticPaletteFactory;
import com.metallum.client.gi.semantic.GiSemanticController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keeps frozen GI material keys aligned with the client's synchronized block tags. */
@Mixin(ClientPacketListener.class)
abstract class GiSemanticTagsMixin {
    // After the packet thread fence, configuration tags are applied before this creates the client world and
    // Sodium manager. Publish current families before any worker receives its palette.
    @Inject(method = "handleLogin", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V",
            shift = At.Shift.AFTER), require = 1, allow = 1)
    private void metallum$refreshGiLoginTags(final ClientboundLoginPacket packet, final CallbackInfo ci) {
        metallum$refreshGiTagPalette();
    }

    @Inject(method = "handleUpdateTags", at = @At("RETURN"))
    private void metallum$refreshGiLiveTags(final ClientboundUpdateTagsPacket packet, final CallbackInfo ci) {
        if (metallum$refreshGiTagPalette()) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null) {
                // The same entrypoint as F3+A: accepted meshes must use the new
                // material families, including outer clipmaps and existing sections.
                minecraft.levelExtractor.allChanged();
            }
        }
    }

    private static boolean metallum$refreshGiTagPalette() {
        GiSemanticController controller = GiSemanticController.global();
        try {
            return controller.refreshMaterialTags(GiSemanticPaletteFactory.seeds());
        } catch (Throwable failure) {
            // Keep old in-flight keys stale if rebuilding the complete palette fails.
            controller.advanceMaterialAtlasEpoch();
            Metallum.LOGGER.warn("GI material tag palette could not be refreshed; waiting for a complete atlas", failure);
            // A failed publication also invalidated old accepted meshes.
            return true;
        }
    }
}
