package com.metallum.mixin.render;

import com.metallum.client.gui.style.LiveWorldPreviewCapturer;
import com.metallum.client.hdr.HdrUiRenderTarget;
import com.metallum.client.hdr.TemporalDebugCrosshair;
import com.metallum.client.metal.render.MetalHdrFrame;
import com.metallum.client.metal.render.MetalGpuTiming;
import com.metallum.client.metal.render.MetalGpuTimingStage;
import com.mojang.blaze3d.framegraph.FrameGraphBuilder;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.renderer.CubeMap;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelTargetBundle;
import net.minecraft.client.renderer.PostChain;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Group;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

@Mixin(GuiRenderer.class)
abstract class GuiRendererHdrMixin {
    @Unique
    private RenderTarget metallum$drawTarget;

    @Inject(
            method = "render",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/CubeMap;render(FF)V"
            ),
            require = 1
    )
    private void metallum$prepareSdrPanoramaTarget(final CallbackInfo ci) {
        GameRenderer renderer = Minecraft.getInstance().gameRenderer;
        HdrUiRenderTarget.begin(renderer.mainRenderTarget());
    }

    @Redirect(
            method = "draw",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/GameRenderer;mainRenderTarget()Lcom/mojang/blaze3d/pipeline/RenderTarget;",
                    ordinal = 0
            ),
            require = 1
    )
    private RenderTarget metallum$drawGuiIntoSdrTarget(final GameRenderer renderer) {
        this.metallum$drawTarget = HdrUiRenderTarget.begin(renderer.mainRenderTarget());
        LiveWorldPreviewCapturer.onCaptureAfterWorldBeforeGui(renderer.mainRenderTarget());
        TemporalDebugCrosshair.draw(this.metallum$drawTarget);
        MetalGpuTiming.begin(MetalGpuTimingStage.UI);
        return this.metallum$drawTarget;
    }

    @Redirect(
            method = "draw",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/GameRenderer;processBlurEffect()V"
            ),
            require = 1
    )
    private void metallum$blurSdrUiBackdrop(final GameRenderer renderer) {
        RenderTarget uiTarget = HdrUiRenderTarget.activeTarget();
        if (uiTarget == null) {
            renderer.processBlurEffect();
            return;
        }

        if (!HdrUiRenderTarget.shouldProcessSdrBackdropBlur()) {
            // Match vanilla's menu radius and six-pass sequence, but keep the
            // intermediate image in FP16. Native code first composes the HDR
            // world with every GUI draw before the blur marker, then resolves
            // one blurred result back into matching HDR and SDR-seed targets.
            float radius = Minecraft.getInstance().options.menuBackgroundBlurriness().get();
            HdrUiRenderTarget.processCoherentBackdropBlur(radius);
            return;
        }

        PostChain blur = Minecraft.getInstance().getShaderManager().getPostChain(
                GameRendererAccessor.metallum$getBlurPostChainId(),
                LevelTargetBundle.MAIN_TARGETS
        );
        if (blur != null) {
            HdrUiRenderTarget.ensureBackdropMaterialized();
            FrameGraphBuilder frame = new FrameGraphBuilder();
            PostChain.TargetBundle targets = PostChain.TargetBundle.of(
                    PostChain.MAIN_TARGET_ID,
                    frame.importExternal("main", uiTarget)
            );
            blur.addToFrame(frame, uiTarget.width, uiTarget.height, targets);
            frame.execute(((GameRendererAccessor) renderer).metallum$getResourcePool());
            // The UI texture now contains a deliberately blurred copy of the
            // world. A sharp HDR scene delta must not be composited back over
            // that backdrop during presentation.
            HdrUiRenderTarget.markBackdropBlurred();
        }
    }

    // A failed GUI seed can fall back to MainTarget for this frame.
    @Group(name = "metallumOutputScissor", min = 1, max = 1)
    @ModifyArgs(method = "enableScissor", require = 0, at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderPass;enableScissor(IIII)V"))
    private void metallum$scaleBlaze3dScissor(final Args args) {
        metallum$scaleScissorToOutput(args);
    }

    @Group(name = "metallumOutputScissor", min = 1, max = 1)
    @ModifyArgs(method = "enableScissor", require = 0, at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/commands/RenderPass;enableScissor(IIII)V"))
    private void metallum$scaleRenderPearlScissor(final Args args) {
        metallum$scaleScissorToOutput(args);
    }

    @Unique
    private void metallum$scaleScissorToOutput(final Args args) {
        Minecraft minecraft = Minecraft.getInstance();
        var window = minecraft.gameRenderer.gameRenderState().windowRenderState;
        RenderTarget target = this.metallum$drawTarget;
        if (target == null || window.width <= 0 || window.height <= 0
                || (target.width == window.width && target.height == window.height)) return;
        double scaleX = (double) target.width / window.width;
        double scaleY = (double) target.height / window.height;

        int x = args.get(0);
        int y = args.get(1);
        int width = args.get(2);
        int height = args.get(3);
        int left = (int) Math.round(x * scaleX);
        int bottom = (int) Math.round(y * scaleY);
        args.setAll(left, bottom, (int) Math.round((x + width) * scaleX) - left,
                (int) Math.round((y + height) * scaleY) - bottom);
    }

    @Inject(method = "draw", at = @At("RETURN"))
    private void metallum$publishSdrUiTarget(final CallbackInfo ci) {
        if (this.metallum$drawTarget == null) {
            // GuiRenderer skips its target lookup for an empty draw list (F1).
            // The current world still needs the same MetalFX resolve and presentation layout.
            RenderTarget mainTarget = Minecraft.getInstance().gameRenderer.mainRenderTarget();
            if (MetalHdrFrame.isSceneReadyForUi(mainTarget.getColorTextureView())) {
                HdrUiRenderTarget.begin(mainTarget);
            }
        } else {
            MetalGpuTiming.end();
        }
        HdrUiRenderTarget.finish();
        this.metallum$drawTarget = null;
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void metallum$destroySdrUiTarget(final CallbackInfo ci) {
        TemporalDebugCrosshair.close();
        HdrUiRenderTarget.destroy();
    }
}
