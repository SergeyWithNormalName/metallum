package com.metallum.client.compat.vanilla.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.metallum.client.compat.vanilla.VanillaTerrainSectionData;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(targets = "net.minecraft.client.renderer.chunk.SectionRenderDispatcher$RenderSection$CompileTask")
abstract class SectionCompileTaskMixin implements VanillaTerrainSectionData.TicketSlot {
    @Unique private VanillaTerrainSectionData.Tickets metallum$tickets;

    @Override
    public void metallum$setTerrainTickets(VanillaTerrainSectionData.Tickets tickets) {
        metallum$tickets = tickets;
    }

    @WrapOperation(method = "doTask", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/chunk/SectionCompiler;compile(Lnet/minecraft/core/SectionPos;"
                    + "Lnet/minecraft/client/renderer/chunk/RenderSectionRegion;"
                    + "Lcom/mojang/blaze3d/vertex/VertexSorting;Lnet/minecraft/client/renderer/SectionBufferBuilderPack;)"
                    + "Lnet/minecraft/client/renderer/chunk/SectionCompiler$Results;"))
    private SectionCompiler.Results metallum$activateTickets(SectionCompiler compiler, SectionPos origin,
                                                            RenderSectionRegion region, VertexSorting sorting,
                                                            SectionBufferBuilderPack buffers,
                                                            Operation<SectionCompiler.Results> original) {
        if (metallum$tickets == null) return original.call(compiler, origin, region, sorting, buffers);
        return ScopedValue.where(VanillaTerrainSectionData.COMPILING, metallum$tickets)
                .call(() -> original.call(compiler, origin, region, sorting, buffers));
    }
}
