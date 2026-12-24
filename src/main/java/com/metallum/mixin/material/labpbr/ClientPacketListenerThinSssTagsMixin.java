package com.metallum.mixin.material.labpbr;

import com.metallum.client.material.labpbr.ThinSssSpriteIndex;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.common.ClientboundUpdateTagsPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Publishes fallback only after the complete synchronized block-tag set has been applied. */
@Mixin(ClientPacketListener.class)
abstract class ClientPacketListenerThinSssTagsMixin {
    @Inject(method = "handleUpdateTags", at = @At("RETURN"))
    private void metallum$refreshThinSssAfterTags(ClientboundUpdateTagsPacket packet, CallbackInfo ci) {
        ThinSssSpriteIndex.tagsApplied();
    }
}
