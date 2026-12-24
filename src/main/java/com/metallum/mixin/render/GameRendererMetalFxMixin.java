package com.metallum.mixin.render;

import com.metallum.client.lighting.EnvironmentDescriptor;
import com.metallum.client.lighting.LightningEnvironmentPolicy;
import com.metallum.client.gi.live.GiLiveRuntime;
import com.metallum.client.gi.source.GiEnvironmentObservationLatch;
import com.metallum.client.gi.source.GiDirectSourceRuntime;
import com.metallum.client.gi.transport.GiTransportRuntime;
import com.metallum.client.lighting.SurfaceMaterialPolicy;
import com.metallum.client.lighting.water.WaterCausticsPolicy;
import com.metallum.client.metalfx.MetalFxTemporalScaling;
import com.metallum.client.metalfx.MetalFxRenderSettings;
import com.metallum.client.metalfx.MetalFxUpscaling;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.renderer.style.CaveHorizon;
import com.metallum.client.renderer.style.VisualStyleRuntime;
import com.metallum.client.renderer.temporal.FrameCapture;
import com.metallum.client.renderer.temporal.FrameState;
import com.metallum.client.renderer.temporal.Matrix4;
import com.metallum.client.renderer.temporal.TemporalJitterProjection;
import com.metallum.client.renderer.temporal.TemporalResetEvents;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.state.GameRenderState;
import net.minecraft.client.renderer.state.LightmapRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.SkyRenderState;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.level.MoonPhase;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import com.metallum.client.renderer.terrain.TerrainProjectionAccess;
import org.joml.Matrix4f;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.ref.WeakReference;

/** Keeps world render targets low-resolution while window and GUI state stay native-resolution. */
@Mixin(GameRenderer.class)
abstract class GameRendererMetalFxMixin {
    @Inject(method = "extractOptions", at = @At("RETURN"))
    private void metallum$useClassicTransparency(final CallbackInfo ci) {
        if (MetalDevice.getInstance() != null) {
            this.gameRenderState.optionsRenderState.improvedTransparency = false;
        }
    }

    @Shadow @Final
    private RenderTarget mainRenderTarget;
    @Shadow @Final
    private Minecraft minecraft;
    @Shadow @Final
    private GameRenderState gameRenderState;

    private final Matrix4f metallum$cameraInverse = new Matrix4f();
    private final Matrix4f metallum$jitteredProjection = new Matrix4f();
    private final Matrix4f metallum$postProjectionTransform = new Matrix4f();
    private final Matrix4f metallum$hudProjection = new Matrix4f();
    private FrameState.JitterOffset metallum$hudJitter;
    // GameRenderer survives disconnects. A strong camera reference would retain its level.
    private WeakReference<Entity> metallum$previousCameraEntity;
    private Object metallum$dimensionKey;
    private long metallum$dimensionIdentity;
    private float metallum$cloudLightningFlash;
    private final GiEnvironmentObservationLatch metallum$giEnvironmentLatch =
            new GiEnvironmentObservationLatch();

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void metallum$beginRendererFrame(final CallbackInfo ci) {
        MetalDevice device = MetalDevice.getInstance();
        if (device != null && !device.matchesAdmittedRenderExtent(
                this.mainRenderTarget.width, this.mainRenderTarget.height)) {
            // A deferred or failed resize can leave the old MainTarget in place.
            // Its attachments cannot be used with the new generation.
            device.invalidateFrameForResizeBoundary();
            ci.cancel();
            return;
        }
        MetalFxUpscaling.recordRendererFrameStart(System.nanoTime());
    }

    @Inject(method = "render", at = @At("RETURN"))
    private void metallum$recordRendererCpuFrameTime(final CallbackInfo ci) {
        MetalFxUpscaling.recordRendererFrameEnd(System.nanoTime());
    }

    @Redirect(
            method = "render",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/GameRenderer;resize(II)V"
            )
    )
    private void metallum$preventLateResizeAfterExtraction(
            final GameRenderer renderer,
            final int displayWidth,
            final int displayHeight
    ) {
        MetalFxUpscaling.Dimensions expected = MetalFxUpscaling.effectiveDimensions(
                displayWidth, displayHeight
        );
        if (this.mainRenderTarget.width == expected.renderWidth()
                && this.mainRenderTarget.height == expected.renderHeight()) {
            return;
        }
        MetalDevice device = MetalDevice.getInstance();
        if (device == null) {
            renderer.resize(displayWidth, displayHeight);
        } else {
            // Pre-acquire admission was deferred or missed. Do not mutate targets
            // after extraction; the current presentation is rejected by the guard.
            device.invalidateFrameForResizeBoundary();
        }
    }

    @Inject(method = "resize", at = @At("HEAD"))
    private void metallum$recordDisplaySize(final int width, final int height, final CallbackInfo ci) {
        MetalFxUpscaling.recordDisplaySize(width, height);
    }

    @Redirect(
            method = "resize",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;resize(II)V"
            )
    )
    private void metallum$resizeMainTarget(
            final RenderTarget target,
            final int displayWidth,
            final int displayHeight
    ) {
        MetalFxUpscaling.Dimensions dimensions = MetalFxUpscaling.effectiveDimensions(
                displayWidth,
                displayHeight
        );
        target.resize(dimensions.renderWidth(), dimensions.renderHeight());
    }

    @Redirect(
            method = "resize",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/LevelRenderer;resize(II)V"
            )
    )
    private void metallum$resizeLevelRenderer(
            final LevelRenderer renderer,
            final int displayWidth,
            final int displayHeight
    ) {
        MetalFxUpscaling.Dimensions dimensions = MetalFxUpscaling.effectiveDimensions(
                displayWidth,
                displayHeight
        );
        renderer.resize(dimensions.renderWidth(), dimensions.renderHeight());
    }

    @Redirect(
            method = "renderLevel",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/blaze3d/buffers/GpuBufferSlice;",
                    ordinal = 0
            )
    )
    private GpuBufferSlice metallum$captureFinalWorldProjection(
            final ProjectionMatrixBuffer projectionBuffer,
            final Matrix4f finalProjection,
            final DeltaTracker deltaTracker
    ) {
        this.metallum$hudJitter = null;
        com.metallum.client.hdr.TemporalDebugCrosshair.reset();
        CameraRenderState camera = this.gameRenderState.levelRenderState.cameraRenderState;
        MetalDevice device = MetalDevice.getInstance();
        if (device != null && this.minecraft.level != null) {
            this.metallum$cameraInverse.set(camera.viewRotationMatrix).invert();
            Vec3 position = camera.pos;
            double deltaSeconds = deltaTracker.getRealtimeDeltaTicks() / 20.0;
            if (!camera.projectionMatrix.isFinite()
                    || !camera.viewRotationMatrix.isFinite()
                    || !finalProjection.isFinite()
                    || !this.metallum$cameraInverse.isFinite()
                    || !Double.isFinite(position.x)
                    || !Double.isFinite(position.y)
                    || !Double.isFinite(position.z)
                    || !Double.isFinite(deltaSeconds)
                    || deltaSeconds < 0.0
                    || !Float.isFinite(camera.depthFar)
                    || camera.depthFar <= 0.05f) {
                return projectionBuffer.getBuffer(finalProjection);
            }
            int displayWidth = MetalFxUpscaling.configuredDisplayWidth(this.mainRenderTarget.width);
            int displayHeight = MetalFxUpscaling.configuredDisplayHeight(this.mainRenderTarget.height);
            var outputExtent = device.admittedOutputExtent();
            if (outputExtent != null) {
                displayWidth = outputExtent.width();
                displayHeight = outputExtent.height();
            }
            // Generation publication belongs to the pre-acquire resize boundary.
            Entity cameraEntity = this.minecraft.getCameraEntity();
            WeakReference<Entity> previousCamera = this.metallum$previousCameraEntity;
            if (previousCamera == null || cameraEntity == null || !previousCamera.refersTo(cameraEntity)) {
                if (previousCamera != null) {
                    TemporalResetEvents.signal(FrameState.HistoryResetReason.CAMERA_CUT);
                }
                this.metallum$previousCameraEntity = cameraEntity == null ? null : new WeakReference<>(cameraEntity);
            }

            float jitterX = 0f;
            float jitterY = 0f;
            if (MetalFxTemporalScaling.isActive()
                    || com.metallum.client.renderer.temporal.TemporalDiagnostics.configured()) {
                long nextFrameId = device.frameStateTracker().nextFrameId();
                com.metallum.client.renderer.temporal.FrameState.JitterOffset jitter =
                        com.metallum.client.renderer.temporal.JitterSequence.sample(
                                nextFrameId,
                                1.0,
                                this.mainRenderTarget.width,
                                this.mainRenderTarget.height,
                                displayWidth,
                                displayHeight
                        );
                jitterX = (float) jitter.x();
                jitterY = (float) jitter.y();
            }

            Matrix4f jitteredProjection = this.metallum$jitteredProjection;
            if (jitterX != 0f || jitterY != 0f) {
                // finalProjection is P * B, where B contains view bobbing and
                // portal effects. Applying the classic m20/m21 projection
                // jitter to P * B makes its pixel offset vary with B and scene
                // depth. Build P_jittered * B instead.
                this.metallum$hudJitter = new FrameState.JitterOffset(jitterX, jitterY);
                TemporalJitterProjection.applyBeforePostProjection(
                        jitteredProjection,
                        camera.projectionMatrix,
                        finalProjection,
                        this.metallum$postProjectionTransform,
                        this.metallum$hudJitter,
                        this.mainRenderTarget.width,
                        this.mainRenderTarget.height
                );
            } else {
                jitteredProjection.set(finalProjection);
            }

            Matrix4 view = matrix(camera.viewRotationMatrix);
            Matrix4 cameraMatrix = matrix(this.metallum$cameraInverse);
            Matrix4 projection = matrix(jitteredProjection);
            Matrix4 unjitteredProjection = matrix(camera.projectionMatrix);
            FrameState.Transforms transforms = new FrameState.Transforms(
                    cameraMatrix,
                    view,
                    projection,
                    cameraMatrix,
                    view,
                    unjitteredProjection
            );
            Object dimensionKey = this.minecraft.level.dimension();
            if (dimensionKey != this.metallum$dimensionKey) {
                this.metallum$dimensionKey = dimensionKey;
                this.metallum$dimensionIdentity = stableIdentity(
                        this.minecraft.level.dimension().identifier().toString()
                );
            }
            if (this.minecraft.gameRenderer != null) {
                VisualStyleRuntime.updateFrameContext(
                        this.minecraft.level,
                        this.minecraft.gameRenderer.mainCamera(),
                        (float) deltaSeconds
                );
            }
            this.metallum$cloudLightningFlash = 0.0f;
            EnvironmentDescriptor environment = metallum$environmentDescriptor(camera, deltaTracker);
            long worldIdentity = Integer.toUnsignedLong(
                    System.identityHashCode(this.minecraft.level)
            );
            EnvironmentDescriptor observedGiEnvironment = (GiDirectSourceRuntime.isRequested()
                    || GiTransportRuntime.isRequested())
                    ? GiTransportRuntime.stabilizeDebugEnvironment(
                            this.metallum$dimensionIdentity,
                            metallum$environmentDescriptor(camera, deltaTracker, true)
                    )
                    : EnvironmentDescriptor.NONE;
            EnvironmentDescriptor giEnvironment = observedGiEnvironment;
            boolean giEnvironmentReady = true;
            if (GiLiveRuntime.isRequested()) {
                // The extractor refreshes all physical sky coefficients together only on this
                // boundary. Retain that coherent source packet across intervening render submits;
                // interpolated raw sun values are not a new source authority between ticks.
                EnvironmentDescriptor coherentGiEnvironment =
                        this.metallum$giEnvironmentLatch.observe(
                                this.minecraft.level, observedGiEnvironment,
                                this.gameRenderState.lightmapRenderState.needsUpdate
                        );
                giEnvironmentReady = coherentGiEnvironment != null;
                giEnvironment = giEnvironmentReady
                        ? coherentGiEnvironment : EnvironmentDescriptor.NONE;
            }
            com.metallum.client.lighting.cloud.CloudShadowFrameState cloudShadow =
                    metallum$cloudShadowFrameState(environment, deltaTracker, device);
            // Surface film remaps even trace precipitation to a wet material. The cloud deck
            // needs the original interpolated rain level for a continuous atmospheric transition.
            float cloudRain = this.minecraft.level.getRainLevel(deltaTracker.getGameTimeDeltaPartialTick(false));
            device.publishFrameState(new FrameCapture(
                    transforms,
                    new FrameState.CameraPosition(position.x, position.y, position.z),
                    deltaSeconds,
                    0.05,
                    camera.depthFar,
                    worldIdentity,
                    this.metallum$dimensionIdentity,
                    environment,
                    cloudShadow,
                    giEnvironment,
                    giEnvironmentReady
            ), cloudRain, this.metallum$cloudLightningFlash);
            // Keep lighting extraction intact. Only suppress the background
            // draws that would otherwise replace the dark fog clear color.
            if (CaveHorizon.enclosed(camera.fogData)) {
                this.gameRenderState.levelRenderState.skyRenderState.skybox = DimensionType.Skybox.NONE;
                this.gameRenderState.levelRenderState.cloudColor = 0;
            }
            // Sodium copies the projection argument before this redirect
            // replaces it. Its terrain uniforms must use the same raster
            // projection as vanilla and the Temporal depth/motion packet.
            if ((Object) this instanceof TerrainProjectionAccess terrain
                    && terrain.metallum$terrainRasterProjection() instanceof Matrix4f terrainProjection) {
                terrainProjection.set(jitteredProjection);
            }
            return projectionBuffer.getBuffer(jitteredProjection);
        }
        return projectionBuffer.getBuffer(finalProjection);
    }

    // MetalFX resolves the hand and held item together with the world.
    // Keep vanilla's HUD FOV, but sample it at the same subpixel position.
    @Redirect(
            method = "renderLevel",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lnet/minecraft/client/renderer/Projection;)Lcom/mojang/blaze3d/buffers/GpuBufferSlice;"
            )
    )
    private GpuBufferSlice metallum$jitter3dHud(
            final ProjectionMatrixBuffer buffer,
            final net.minecraft.client.renderer.Projection projection
    ) {
        if (this.metallum$hudJitter == null) {
            return buffer.getBuffer(projection);
        }
        Matrix4f matrix = projection.getMatrix(this.metallum$hudProjection);
        TemporalJitterProjection.apply(matrix, this.metallum$hudJitter,
                this.mainRenderTarget.width, this.mainRenderTarget.height);
        return buffer.getBuffer(matrix);
    }

    @Shadow @Final
    private net.minecraft.client.renderer.Projection hudProjection;

    // Thin F3 axes can disappear between samples at low render scales.
    @Redirect(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/DebugCrosshairRenderer;render(Lnet/minecraft/client/renderer/state/level/CameraRenderState;I)V"))
    private void metallum$renderDebugAxes(net.minecraft.client.renderer.DebugCrosshairRenderer renderer,
                                           CameraRenderState camera, int scale) {
        if (this.metallum$hudJitter == null) {
            renderer.render(camera, scale);
        } else {
            com.metallum.client.hdr.TemporalDebugCrosshair.defer(renderer, camera, scale, this.hudProjection);
        }
    }

    private com.metallum.client.lighting.cloud.CloudShadowFrameState metallum$cloudShadowFrameState(
            final EnvironmentDescriptor environment,
            final DeltaTracker deltaTracker,
            final MetalDevice device
    ) {
        if (this.minecraft == null || this.minecraft.options == null || this.gameRenderState == null
                || this.gameRenderState.levelRenderState.skyRenderState.skybox != DimensionType.Skybox.OVERWORLD) {
            return com.metallum.client.lighting.cloud.CloudShadowFrameState.disabled();
        }
        net.minecraft.client.CloudStatus cloudStatus = this.minecraft.options.cloudStatus().get();
        float cloudHeight = this.gameRenderState.levelRenderState.cloudHeight;
        int cloudColor = this.gameRenderState.levelRenderState.cloudColor;
        SkyRenderState sky = this.gameRenderState.levelRenderState.skyRenderState;
        int cloudRange = this.minecraft.options.cloudRange().get();
        long gameTime = this.gameRenderState.levelRenderState.gameTime;
        float partialTick = deltaTracker.getGameTimeDeltaPartialTick(false);
        com.metallum.client.lighting.cloud.CloudShadowSource source = device.cloudShadowSource();
        return com.metallum.client.lighting.cloud.CloudShadowFrameState.extract(
                cloudStatus,
                cloudHeight,
                cloudColor,
                sky.skyColor,
                sky.sunriseAndSunsetColor,
                cloudRange,
                gameTime,
                partialTick,
                environment,
                source,
                sky.starAngle,
                sky.starBrightness,
                sky.rainBrightness
        );
    }

    private EnvironmentDescriptor metallum$environmentDescriptor(
            final CameraRenderState camera,
            final DeltaTracker deltaTracker
    ) {
        return metallum$environmentDescriptor(camera, deltaTracker, false);
    }

    private EnvironmentDescriptor metallum$environmentDescriptor(
            final CameraRenderState camera,
            final DeltaTracker deltaTracker,
            final boolean directSource
    ) {
        EnvironmentDescriptor.Medium medium = directSource
                ? EnvironmentDescriptor.Medium.AIR
                : switch (camera.fogType) {
            case WATER -> EnvironmentDescriptor.Medium.WATER;
            case LAVA -> EnvironmentDescriptor.Medium.LAVA;
            case POWDER_SNOW -> EnvironmentDescriptor.Medium.POWDER_SNOW;
            default -> EnvironmentDescriptor.Medium.AIR;
        };
        SkyRenderState sky = this.gameRenderState.levelRenderState.skyRenderState;
        DimensionType.Skybox skybox = sky.skybox;
        float ambient = Math.max(this.minecraft.level.dimensionType().ambientLight(), 0.0f);
        boolean submergedOverworld = medium == EnvironmentDescriptor.Medium.WATER
                && this.minecraft.level.dimensionType().skybox() == DimensionType.Skybox.OVERWORLD;
        if (skybox == DimensionType.Skybox.OVERWORLD || submergedOverworld) {
            float partialTick = deltaTracker.getGameTimeDeltaPartialTick(false);
            float rain = SurfaceMaterialPolicy.rainWetnessTarget(
                    this.minecraft.level.getRainLevel(partialTick));
            float thunder = this.minecraft.level.getThunderLevel(partialTick);
            // Minecraft 26.2 publishes data-driven sky intensity, tint, and ambient separately.
            // Keep the raw coefficients: EnvironmentDescriptor converts the reflected-diffuse
            // scale to the irradiance units consumed by the L4 Lambert shader.
            LightmapRenderState lightmap = this.gameRenderState.lightmapRenderState;
            Vector3fc skyLightTint = lightmap.skyLightColor;
            Vector3fc ambientLight = lightmap.ambientColor;
            float sunAngle = sky.sunAngle;
            MoonPhase phase = sky.moonPhase;
            if (submergedOverworld) {
                // The sky draw state can be absent underwater. Read the same live
                // attributes as SkyRenderer so shadows and shafts still have a sun.
                var attributes = this.minecraft.gameRenderer.mainCamera().attributeProbe();
                sunAngle = attributes.getValue(EnvironmentAttributes.SUN_ANGLE, partialTick)
                        * ((float) Math.PI / 180.0f);
                phase = attributes.getValue(EnvironmentAttributes.MOON_PHASE, partialTick);
            }
            float phaseBrightness = phase == null
                    ? 1.0f
                    : switch (phase) {
                        case FULL_MOON -> 1.0f;
                        case WANING_GIBBOUS, WAXING_GIBBOUS -> 0.75f;
                        case THIRD_QUARTER, FIRST_QUARTER -> 0.50f;
                        case WANING_CRESCENT, WAXING_CRESCENT -> 0.25f;
                        case NEW_MOON -> 0.08f;
                    };
            float waterSurfaceY = 64.0f;
            LightningEnvironmentPolicy.FlashContribution flash = LightningEnvironmentPolicy.FlashContribution.NONE;
            if (!directSource && camera.pos != null && this.minecraft.level != null) {
                waterSurfaceY = WaterCausticsPolicy.resolveWaterSurfaceY(
                        this.minecraft.level,
                        camera.pos.x,
                        camera.pos.y,
                        camera.pos.z
                );
                flash = LightningEnvironmentPolicy.evaluate(
                        camera.pos.x,
                        camera.pos.y,
                        camera.pos.z,
                        partialTick,
                        medium
                );
                if (!this.minecraft.options.hideLightningFlash().get()) {
                    this.metallum$cloudLightningFlash = flash.flashStrength();
                }
            }
            var resolvedFrame = VisualStyleRuntime.activeResolvedFrame();
            return EnvironmentDescriptor.celestial(
                    medium,
                    sunAngle,
                    skyLightTint.x(),
                    skyLightTint.y(),
                    skyLightTint.z(),
                    lightmap.skyFactor,
                    ambientLight.x(),
                    ambientLight.y(),
                    ambientLight.z(),
                    rain,
                    thunder,
                    phaseBrightness,
                    resolvedFrame.profile().celestialLighting(),
                    waterSurfaceY,
                    flash,
                    phase != null ? phase.index() : 0
            );
        }
        var resolvedFrame = VisualStyleRuntime.activeResolvedFrame();
        if (skybox == DimensionType.Skybox.END) {
            float r = 0.11f + ambient * 0.35f;
            float g = 0.075f + ambient * 0.25f;
            float b = 0.16f + ambient * 0.45f;
            if (resolvedFrame.ambientColorWeight() > 1.0e-4f && resolvedFrame.ambientColorOverride() != null) {
                var ov = resolvedFrame.ambientColorOverride();
                float w = resolvedFrame.ambientColorWeight();
                r = r + (ov.red() * (ambient + 0.12f) - r) * w;
                g = g + (ov.green() * (ambient + 0.12f) - g) * w;
                b = b + (ov.blue() * (ambient + 0.12f) - b) * w;
            }
            if (resolvedFrame.ambientIntensityWeight() > 1.0e-4f) {
                float scale = 1.0f + (resolvedFrame.ambientIntensityOverride() - 1.0f) * resolvedFrame.ambientIntensityWeight();
                r *= scale;
                g *= scale;
                b *= scale;
            }
            return EnvironmentDescriptor.ambientOnly(
                    EnvironmentDescriptor.Profile.END,
                    medium,
                    Math.max(0.0f, r),
                    Math.max(0.0f, g),
                    Math.max(0.0f, b)
            );
        }
        // Do not read the remaining SkyRenderState fields here. Minecraft only resets skybox,
        // so those values may still describe the previous Overworld frame.
        float neutral = Math.max(ambient, 0.055f);
        float nr = neutral * 1.04f;
        float ng = neutral;
        float nb = neutral * 0.94f;
        // Leave GI injection and custom ambient overrides independent of the air fill.
        if (!directSource && medium == EnvironmentDescriptor.Medium.AIR
                && this.minecraft.level.dimension() == net.minecraft.world.level.Level.NETHER
                && !resolvedFrame.profile().atmosphere().isVanillaIdentity()) {
            float fill = resolvedFrame.netherWeight();
            nr += 0.135f * fill;
            ng += 0.110f * fill;
            nb += 0.125f * fill;
        }
        if (resolvedFrame.ambientColorWeight() > 1.0e-4f && resolvedFrame.ambientColorOverride() != null) {
            var ov = resolvedFrame.ambientColorOverride();
            float w = resolvedFrame.ambientColorWeight();
            nr = nr + (ov.red() * neutral - nr) * w;
            ng = ng + (ov.green() * neutral - ng) * w;
            nb = nb + (ov.blue() * neutral - nb) * w;
        }
        if (resolvedFrame.ambientIntensityWeight() > 1.0e-4f) {
            float scale = 1.0f + (resolvedFrame.ambientIntensityOverride() - 1.0f) * resolvedFrame.ambientIntensityWeight();
            nr *= scale;
            ng *= scale;
            nb *= scale;
        }
        return EnvironmentDescriptor.ambientOnly(
                EnvironmentDescriptor.Profile.AMBIENT_ONLY,
                medium,
                Math.max(0.0f, nr),
                Math.max(0.0f, ng),
                Math.max(0.0f, nb)
        );
    }

    @Redirect(
            method = "renderLevel",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/CommandEncoder;clearDepthTexture(Lcom/mojang/blaze3d/textures/GpuTexture;D)V"
            )
    )
    private void metallum$diagnoseWorldBeforeUiDepthClear(
            final CommandEncoder encoder,
            final GpuTexture depthTexture,
            final double clearDepth,
            final DeltaTracker deltaTracker
    ) {
        MetalDevice device = MetalDevice.getInstance();
        if (device != null) {
            device.encodeTemporalDiagnostics(depthTexture);
        }
        if (device != null) device.createCommandEncoder().tagSignedMetalLabPreHandDepthClear(true);
        try {
            encoder.clearDepthTexture(depthTexture, clearDepth);
        } finally {
            if (device != null) device.createCommandEncoder().tagSignedMetalLabPreHandDepthClear(false);
        }
    }

    @Redirect(
            method = "render",
            at = @At(
                    value = "FIELD",
                    target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;width:I",
                    ordinal = 0
            )
    )
    private int metallum$compareDisplayWidth(final RenderTarget target) {
        return target instanceof MainTarget && (MetalFxUpscaling.isActive()
                || MetalFxUpscaling.outputResolution() != MetalFxRenderSettings.OutputResolution.NATIVE)
                ? MetalFxUpscaling.configuredDisplayWidth(target.width)
                : target.width;
    }

    @Redirect(
            method = "render",
            at = @At(
                    value = "FIELD",
                    target = "Lcom/mojang/blaze3d/pipeline/RenderTarget;height:I",
                    ordinal = 0
            )
    )
    private int metallum$compareDisplayHeight(final RenderTarget target) {
        return target instanceof MainTarget && (MetalFxUpscaling.isActive()
                || MetalFxUpscaling.outputResolution() != MetalFxRenderSettings.OutputResolution.NATIVE)
                ? MetalFxUpscaling.configuredDisplayHeight(target.height)
                : target.height;
    }

    private static Matrix4 matrix(final Matrix4f value) {
        return Matrix4.ofJoml(value);
    }

    private static long stableIdentity(final String value) {
        long hash = 0xcbf29ce484222325L;
        for (int index = 0; index < value.length(); index++) {
            hash ^= value.charAt(index);
            hash *= 0x100000001b3L;
        }
        return hash & Long.MAX_VALUE;
    }
}
