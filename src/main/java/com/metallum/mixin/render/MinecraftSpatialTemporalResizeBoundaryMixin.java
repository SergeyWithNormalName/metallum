package com.metallum.mixin.render;

import com.metallum.client.metalfx.DrsResolutionOverlayHud;
import com.metallum.client.metalfx.MetalFxUpscaling;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.metal.render.MetalHdrFrame;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.platform.FramerateLimitTracker;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class MinecraftSpatialTemporalResizeBoundaryMixin {
    @Unique
    private boolean metallum$resizeBoundaryAttempted;
    @Unique
    private boolean metallum$resizeBoundaryDeferred;

    @ModifyConstant(method = "renderFrame(Z)V", constant = @Constant(intValue = 260))
    private int metallum$allowExplicitHighRefreshCap(final int unlimited) {
        // Vanilla uses 260 as an unlimited sentinel, while MetalFX can explicitly cap there or above.
        if (MetalFxUpscaling.isFpsLimitActive() && ((Minecraft) (Object) this).getFramerateLimitTracker()
                .getThrottleReason() == FramerateLimitTracker.FramerateThrottleReason.NONE) {
            return Integer.MAX_VALUE;
        }
        return unlimited;
    }

    @Inject(method = "renderFrame(Z)V", at = @At("HEAD"))
    private void metallum$resetBoundaryAttempt(final boolean renderLevel, final CallbackInfo ci) {
        this.metallum$resizeBoundaryAttempted = false;
        this.metallum$resizeBoundaryDeferred = false;
        Minecraft minecraft = (Minecraft) (Object) this;
        MetalFxUpscaling.observeWorldForDynamicResolution(minecraft.level);
        MetalFxUpscaling.setWorldFrameActive(MetalHdrFrame.shouldCaptureWorldScene(
                minecraft.isGameLoadFinished(), renderLevel, minecraft.level != null
        ));
        DrsResolutionOverlayHud.onFrameStart();
    }

    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/GpuSurface;present()V",
                    shift = At.Shift.AFTER
            )
    )
    private void metallum$recordCpuFrameOnPresent(final boolean renderLevel, final CallbackInfo ci) {
        DrsResolutionOverlayHud.onFramePresent();
        MetalDevice device = MetalDevice.getInstance();
        if (device != null) device.afterLoadingPresent();
    }

    /**
     * Benchmark drive runs at renderFrame HEAD. Vanilla then applies fullscreen and
     * surface configuration. Admit physical display/render extents before drawable
     * acquire, scene extraction, or the first command buffer for this frame.
     */
    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/GpuSurface;acquireNextTexture()V",
                    shift = At.Shift.BEFORE
            )
    )
    private void metallum$admitBeforeAcquire(final boolean renderLevel, final CallbackInfo ci) {
        this.metallum$prepareResizeBoundary();
    }

    /**
     * Minecraft still extracts/renders when minimized or when surface configure/acquire
     * failed. In those no-acquire paths, run the same admission before GameRenderer.update
     * and extraction; minimized/zero extents remain deferred by the shared helper.
     */
    @Inject(
            method = "renderFrame(Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/GameRenderer;update(Lnet/minecraft/client/DeltaTracker;)V",
                    shift = At.Shift.BEFORE
            )
    )
    private void metallum$admitNoAcquireFrameBeforeUpdate(
            final boolean renderLevel,
            final CallbackInfo ci
    ) {
        this.metallum$prepareResizeBoundary();
    }

    @Inject(method = "renderFrame(Z)V", at = @At("TAIL"))
    private void metallum$retryDeferredResizeAfterFrame(final boolean renderLevel, final CallbackInfo ci) {
        if (this.metallum$resizeBoundaryDeferred && MetalFxUpscaling.isWorldFrameActive()) {
            // Retry after submission, before next-frame tick work can reopen the encoder.
            // The shared boundary still checks for an open buffer before consuming feedback.
            this.metallum$resizeBoundaryAttempted = false;
            this.metallum$prepareResizeBoundary();
        }
    }

    @Unique
    private void metallum$prepareResizeBoundary() {
        if (this.metallum$resizeBoundaryAttempted) {
            return;
        }
        this.metallum$resizeBoundaryAttempted = true;

        Minecraft minecraft = (Minecraft) (Object) this;
        Window window = minecraft.getWindow();
        int displayWidth = window.getWidth();
        int displayHeight = window.getHeight();
        if (window.isMinimized() || displayWidth <= 0 || displayHeight <= 0) {
            return;
        }

        MetalDevice device = MetalDevice.getInstance();
        // Tick tasks can open the shared encoder before renderFrame. Preserve its
        // captured generation and leave the DRS sample/resize request unconsumed.
        this.metallum$resizeBoundaryDeferred = device != null && device.hasOpenCommandBufferForResizeBoundary();
        if (this.metallum$resizeBoundaryDeferred) {
            return;
        }
        if (device != null) {
            device.refreshFrameInterpolationRuntimeHealthBeforeResize();
            device.prepareFrameInterpolationPolicyForResizeBoundary();
        }

        // These are physical framebuffer pixels, not logical GUI size or the current
        // (possibly scaled) main target size. Record before deriving either extent.
        MetalFxUpscaling.recordDisplaySize(displayWidth, displayHeight);
        MetalFxUpscaling.updateDynamicResolution();
        MetalFxUpscaling.Dimensions dimensions = MetalFxUpscaling.effectiveDimensions(
                displayWidth, displayHeight
        );
        GameRenderer renderer = minecraft.gameRenderer;
        RenderTarget mainTarget = renderer.mainRenderTarget();
        if (mainTarget.width != dimensions.renderWidth()
                || mainTarget.height != dimensions.renderHeight()) {
            renderer.resize(displayWidth, displayHeight);
        }
        if (device != null) {
            device.publishRendererGenerationState(displayWidth, displayHeight);
        }
        // A failed resize/publication throws before this clear, so the request retries.
        MetalFxUpscaling.consumePendingResize();
    }
}
