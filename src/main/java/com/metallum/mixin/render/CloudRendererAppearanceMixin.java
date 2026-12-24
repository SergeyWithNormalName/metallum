package com.metallum.mixin.render;

import com.metallum.client.lighting.cloud.CloudSlabMesh;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.metal.render.PlanarReflectionRenderer;
import com.metallum.client.renderer.style.CloudStyleProfile;
import com.metallum.client.renderer.style.VisualStyleRuntime;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.CloudRenderer;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.ByteBuffer;

@Mixin(CloudRenderer.class)
abstract class CloudRendererAppearanceMixin {
    @Shadow private boolean needsRebuild;
    @Shadow private CloudRenderer.TextureData texture;

    @Shadow private static int getSizeForCloudDistance(int radius) {
        throw new AssertionError();
    }

    @Unique private CloudRenderer.TextureData metallum$meshSource;
    @Unique private CloudSlabMesh metallum$mesh;
    @Unique private boolean metallum$styledMesh;
    @Unique private int metallum$cameraSide;
    @Unique private int metallum$range;
    @Unique private int metallum$maximumDepth;
    @Unique private boolean metallum$styledFog;

    @Inject(method = "render", at = @At("HEAD"))
    private void metallum$selectMesh(int color, CloudStatus status, float altitude, int range,
                                     Vec3 camera, long gameTime, float partialTick, CallbackInfo ci) {
        MetalDevice device = MetalDevice.getInstance();
        boolean styled = false;
        if (device != null && this.texture != null) {
            Minecraft minecraft = Minecraft.getInstance();
            RenderTarget target = PlanarReflectionRenderer.activeTarget();
            if (target == null) {
                target = minecraft.levelRenderer.cloudsTarget();
                if (target == null) {
                    target = minecraft.gameRenderer.mainRenderTarget();
                }
            }
            boolean fancyPipeline = status == CloudStatus.FANCY && !PlanarReflectionRenderer.isRenderingCloudDraw();
            styled = device.usesStyledCloudMesh(target.getColorTexture(),
                    fancyPipeline ? RenderPipelines.CLOUDS : RenderPipelines.FLAT_CLOUDS);
        }
        CloudStyleProfile appearance = VisualStyleRuntime.activeClouds();
        boolean styledFog = styled && appearance.active();
        int maximumDepth = !styled || appearance.thickness() <= 0.001f ? 0
                : device.usesSimplifiedCloudMesh() ? 1 : 2;
        float relativeBottom = (float) (altitude - camera.y)
                - CloudSlabMesh.MAX_EXTENSION * appearance.thickness();
        int cameraSide = altitude + 4.0f < camera.y ? 1 : relativeBottom > 0.0f ? -1 : 0;
        if (styled != this.metallum$styledMesh || (styled && (cameraSide != this.metallum$cameraSide
                || range != this.metallum$range || maximumDepth != this.metallum$maximumDepth
                || styledFog != this.metallum$styledFog))) {
            this.needsRebuild = true;
        }
        this.metallum$styledMesh = styled;
        this.metallum$cameraSide = cameraSide;
        this.metallum$range = range;
        this.metallum$maximumDepth = maximumDepth;
        this.metallum$styledFog = styledFog;
    }

    @Redirect(method = "render", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/CloudRenderer;getSizeForCloudDistance(I)I"))
    private int metallum$meshBufferSize(int radius) {
        return this.metallum$styledMesh
                ? CloudSlabMesh.bufferSize(CloudSlabMesh.visibleRadius(radius, this.metallum$styledFog))
                : getSizeForCloudDistance(radius);
    }

    @ModifyConstant(method = "render", constant = @Constant(intValue = 3))
    private int metallum$faceStride(int vanillaStride) {
        return this.metallum$styledMesh ? CloudSlabMesh.FACE_BYTES : vanillaStride;
    }

    @Inject(method = "buildMesh", at = @At("HEAD"), cancellable = true)
    private void metallum$buildSlabs(@Coerce Object relativePosition, ByteBuffer buffer,
                                     int centerX, int centerZ, boolean extrude, int radius, CallbackInfo ci) {
        if (this.metallum$styledMesh) {
            if (this.metallum$meshSource != this.texture) {
                this.metallum$meshSource = this.texture;
                this.metallum$mesh = new CloudSlabMesh(this.texture);
            }
            this.metallum$mesh.build(buffer, centerX, centerZ, CloudSlabMesh.visibleRadius(radius, this.metallum$styledFog),
                    extrude, this.metallum$cameraSide, this.metallum$maximumDepth);
            ci.cancel();
        }
    }
}
