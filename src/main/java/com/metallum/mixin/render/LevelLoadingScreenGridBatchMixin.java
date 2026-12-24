package com.metallum.mixin.render;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.metallum.client.gui.loading.LoadingGridFillBatch;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.server.level.progress.ChunkLoadStatusView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(LevelLoadingScreen.class)
abstract class LevelLoadingScreenGridBatchMixin {
    @Unique
    private static final ThreadLocal<LoadingGridFillBatch> metallum$fillBatch = ThreadLocal.withInitial(
            () -> new LoadingGridFillBatch(
                    (context, left, top, right, bottom, color) ->
                            ((GuiGraphicsExtractor) context).fill(left, top, right, bottom, color)
            )
    );

    @WrapMethod(
            method = "extractChunksForRendering(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIIILnet/minecraft/server/level/progress/ChunkLoadStatusView;)V",
            require = 1,
            allow = 1
    )
    private static void metallum$batchChunkStatusGrid(
            final GuiGraphicsExtractor graphics,
            final int centerX,
            final int centerY,
            final int cellExtent,
            final int spacing,
            final ChunkLoadStatusView statusView,
            final Operation<Void> original
    ) {
        final LoadingGridFillBatch batch = metallum$fillBatch.get();
        // Vanilla fills cellExtent pixels and advances by cellExtent + spacing.
        // Any gap means the cells do not cover a solid rectangle.
        final boolean ownsFrame = batch.beginFrame(spacing == 0 && cellExtent > 0);
        try {
            original.call(graphics, centerX, centerY, cellExtent, spacing, statusView);
        } finally {
            if (ownsFrame) {
                batch.endFrame();
            }
        }
    }

    @Redirect(
            method = "extractChunksForRendering(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIIILnet/minecraft/server/level/progress/ChunkLoadStatusView;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;fill(IIIII)V",
                    ordinal = 1
            ),
            require = 1
    )
    private static void metallum$batchChunkStatusCell(
            final GuiGraphicsExtractor graphics,
            final int left,
            final int top,
            final int right,
            final int bottom,
            final int color
    ) {
        metallum$fillBatch.get().submit(graphics, left, top, right, bottom, color);
    }
}
