package com.metallum.client.metal.render;

import com.metallum.client.hdr.MetallumMaterialPreflightGate;
import com.metallum.client.hdr.MetallumMaterialState;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.bridge.SignedMetalLabNative;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.MainTarget;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.systems.RenderSystem;
import java.lang.foreign.MemorySegment;
import net.minecraft.client.Minecraft;

/** Generation-bound primary-scene owner for either a root fixture or live runtime admission.
 * Runtime/codegen and visual acceptance remain unqualified. It ADOPTS the existing actual primary scene/depth and a separately
 * owned persistent packet ring; it never allocates a second full scene, frame buffer or packet ring.
 * Primary color must have selected tracked ShaderWrite before its SOLE native allocation.
 * Initial MainTarget allocation AND inherited resize have opt-in preallocation hooks; their
 * current compiled/codegen/lifecycle qualification remains root-owned.
 * Root alone may attest current artifacts and run this opt-in fixture after qualification.
 */
public final class SignedMetalLabGenerationOwner implements AutoCloseable {
    static final int PARAMETER_STRIDE = 256, PARAMETER_SLOTS = 3;
    private static final int PRIMARY_USAGE = GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_TEXTURE_BINDING
            | GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_COPY_DST;

    /** Explicit ROOT fixture input, not self-verifying proof. Nothing constructs it by default.
     * The receipt must refer to the exact current compiled artifact; flags may be set only after
     * root checks CURRENT raster/normal transforms, covering/native-HDR order and ring authority.
     * Java cannot derive that evidence from enum values, a path, shader comments or compiler options.
     */
    sealed interface Admission permits RootFixtureAttestation, ObservedRuntimeAdmission {
        long rendererGeneration();
        long materialEpoch();
        SignedMetalLabRasterParams.EmittedClipMapping emittedMapping();
        boolean matches(MetalDevice device);
    }

    public record RootFixtureAttestation(String artifactSha256, long rendererGeneration, long materialEpoch,
                                  SignedMetalLabRasterParams.EmittedClipMapping emittedMapping,
                                  boolean currentRasterAndNormalVerified, boolean coveringAndHdrOrderVerified,
                                  boolean mappedSourceRingAuthorityVerified) implements Admission {
        public boolean matches(MetalDevice device) {
            return artifactSha256 != null && artifactSha256.matches("[0-9a-f]{64}") && emittedMapping != null
                    && rendererGeneration == device.rendererGenerationIdForPresentation()
                    && materialEpoch == MetallumMaterialPreflightGate.epoch()
                    && currentRasterAndNormalVerified && coveringAndHdrOrderVerified && mappedSourceRingAuthorityVerified;
        }
    }

    /** Live admission from the current observed pipeline set, never a RootFixtureAttestation.
     * The co-resident JAR origin is only a class-loading consistency check. Current generation,
     * source epoch, emitted mapping, private packet ownership and all live renderer conditions
     * are rechecked here and by the owner/native path. Visual, HDR, motion and cost acceptance
     * remain separate and unqualified. */
    record ObservedRuntimeAdmission(String runtimeOrigin, long rendererGeneration, long materialEpoch,
                                    SignedMetalLabRasterParams.EmittedClipMapping emittedMapping) implements Admission {
        public boolean matches(MetalDevice device) {
            return SignedMetalLabGameProbe.enabled() && runtimeOrigin != null && !runtimeOrigin.isBlank()
                    && emittedMapping != null
                    && device.hasObservedSignedMetalLabRuntimeOrigin(runtimeOrigin)
                    && rendererGeneration == device.rendererGenerationIdForPresentation()
                    && materialEpoch == MetallumMaterialPreflightGate.epoch()
                    && device.signedMetalLabOwnedPacketRing() != null;
        }
    }

    private final MetalDevice device;
    private final MetalCommandEncoder commands;
    private final MainTarget primary;
    private final MetalGpuTexture scene, depth;
    private final MetalGpuBuffer parameterRing;
    private final MemorySegment owner, sceneHandle, depthHandle, parametersHandle;
    private final Admission admission;
    private final int width, height;
    private final long parameterBase;
    private final SignedMetalLabBoundInputs inputs = new SignedMetalLabBoundInputs();
    private final SignedMetalLabRasterParams raster = new SignedMetalLabRasterParams();
    private final SignedMetalLabFrame frame;
    private boolean closed;
    private long attemptedSubmit = Long.MIN_VALUE;

    /** Generation-boundary fixture only. Active CB/setup, ordinary non-ShaderWrite scene, SDR,
     * wrong primary/ring/device/extent or absent root attestation conservatively refuse before
     * native allocation. Native independently verifies kernel names/types/devices, tier/cap/queue.
     */
    static SignedMetalLabGenerationOwner create(MetalDevice device, MetalCommandEncoder commands, MainTarget primary,
            MetalGpuBuffer persistentPacketRing, MemorySegment filterFunction, MemorySegment replaceFunction,
            Admission admission) {
        RenderSystem.assertOnRenderThread();
        if (!SignedMetalLabNative.requested() || device == null || commands == null || primary == null
                || !commands.belongsTo(device) || commands.hasOpenCommandBufferForResizeBoundary()
                || Minecraft.getInstance().gameRenderer.mainRenderTarget() != primary
                || admission == null || !admission.matches(device)
                || !MetallumMaterialState.requiresFp16Scene()
                || (device.hdrOutputMode().nativeValue() != 1 && device.hdrOutputMode().nativeValue() != 2)
                || !(primary.getColorTexture() instanceof MetalGpuTexture scene)
                || !(primary.getDepthTexture() instanceof MetalGpuTexture depth)
                || !scene.belongsTo(device) || !depth.belongsTo(device)
                || scene.isClosed() || depth.isClosed() || !scene.hasSignedMetalLabSceneWrite()
                || scene.getFormat() != GpuFormat.RGBA16_FLOAT || depth.getFormat() != GpuFormat.D32_FLOAT
                || (scene.usage() & PRIMARY_USAGE) != PRIMARY_USAGE
                || scene.getDepthOrLayers() != 1 || scene.getMipLevels() != 1
                || primary.width <= 0 || primary.height <= 0 || primary.width > 8192 || primary.height > 8192
                || scene.getWidth(0) != primary.width || scene.getHeight(0) != primary.height
                || depth.getWidth(0) != primary.width || depth.getHeight(0) != primary.height
                || persistentPacketRing == null || !persistentPacketRing.belongsTo(device)
                || persistentPacketRing.isClosed() || !persistentPacketRing.hasCpuVisibleStorage()
                || persistentPacketRing != device.signedMetalLabOwnedPacketRing()
                || device.signedMetalLabOwnedPacketBase(persistentPacketRing)
                        != SignedMetalLabPacketLayout.ORDINARY_BYTES) return null;
        boolean builtin = MetalNativeBridge.isNullHandle(filterFunction) && MetalNativeBridge.isNullHandle(replaceFunction);
        MemorySegment owner = builtin
                ? SignedMetalLabNative.createBuiltinOwner(device.commandQueue.nativeHandle(), primary.width, primary.height,
                        SignedMetalLabNative.CERTIFIED_CONTRACT)
                : MetalNativeBridge.isNullHandle(filterFunction) || MetalNativeBridge.isNullHandle(replaceFunction)
                    ? MemorySegment.NULL : SignedMetalLabNative.createOwner(device.commandQueue.nativeHandle(), filterFunction,
                        replaceFunction, primary.width, primary.height, SignedMetalLabNative.CERTIFIED_CONTRACT);
        if (MetalNativeBridge.isNullHandle(owner)) return null;
        try {
            return new SignedMetalLabGenerationOwner(device, commands, primary, scene, depth, persistentPacketRing,
                    owner, admission);
        } catch (RuntimeException failure) {
            device.queueResourceRelease(owner);
            throw failure;
        }
    }

    private SignedMetalLabGenerationOwner(MetalDevice device, MetalCommandEncoder commands, MainTarget primary,
            MetalGpuTexture scene, MetalGpuTexture depth, MetalGpuBuffer parameters, MemorySegment owner,
            Admission admission) {
        this.device = device; this.commands = commands; this.primary = primary; this.scene = scene; this.depth = depth;
        this.parameterRing = parameters; this.owner = owner; this.admission = admission;
        this.parameterBase = device.signedMetalLabOwnedPacketBase(parameters);
        this.width = primary.width; this.height = primary.height;
        this.sceneHandle = scene.nativeHandle(); this.depthHandle = depth.nativeHandle();
        this.parametersHandle = parameters.nativeHandle();
        this.frame = new SignedMetalLabFrame(device, owner, this.inputs, this::current);
        this.frame.firstProducer(this::attachFirstProducer);
    }

    boolean current() {
        return !this.closed && this.admission.matches(this.device) && MetallumMaterialState.requiresFp16Scene()
                && (this.device.hdrOutputMode().nativeValue() == 1 || this.device.hdrOutputMode().nativeValue() == 2)
                && Minecraft.getInstance().gameRenderer.mainRenderTarget() == this.primary
                && this.primary.getColorTexture() == this.scene && this.primary.getDepthTexture() == this.depth
                && this.primary.width == this.width && this.primary.height == this.height
                && !this.scene.isClosed() && !this.depth.isClosed() && !this.parameterRing.isClosed()
                && MetalPipelineSupport.sameHandle(this.scene.nativeHandle(), this.sceneHandle)
                && MetalPipelineSupport.sameHandle(this.depth.nativeHandle(), this.depthHandle)
                && MetalPipelineSupport.sameHandle(this.parameterRing.nativeHandle(), this.parametersHandle)
                && this.parameterRing == this.device.signedMetalLabOwnedPacketRing()
                && this.device.signedMetalLabOwnedPacketBase(this.parameterRing) == this.parameterBase;
    }

    /** Actual first-primary-pass hook. Clear-only and preflighted sky/terrain variants may open
     * coverage. A refused prefix never restarts halfway through the same submit. */
    void beforePrimaryPass(MetalGpuTexture color, MetalGpuTexture passDepth, SignedMetalLabWriterKind kind) {
        RenderSystem.assertOnRenderThread();
        if (color != this.scene) return;
        boolean ownerCurrent = current();
        boolean depthMatches = passDepth == this.depth;
        boolean materialWorld = this.device.isMaterialWorldPassActive();
        if (!ownerCurrent || !depthMatches || !materialWorld || kind == SignedMetalLabWriterKind.NONE) {
            reportPrimaryPassRefusal(ownerCurrent, depthMatches, passDepth == null, materialWorld, kind);
            this.commands.cancelSignedMetalLabFrame(this.frame, "PRIMARY_PASS_CONTRACT");
            this.attemptedSubmit = this.commands.currentSubmitIndex();
            return;
        }
        if (this.commands.hasSignedMetalLabFrame()) return;
        long submit = this.commands.currentSubmitIndex();
        if (this.attemptedSubmit == submit) return;
        this.attemptedSubmit = submit;
        if (this.commands.hasSignedMetalLabSceneDraw(this.scene)) return;
        this.commands.beginSignedMetalLabCoverage(this.frame, this.sceneHandle, this.depthHandle);
    }

    private void reportPrimaryPassRefusal(boolean ownerCurrent, boolean depthMatches, boolean depthMissing,
            boolean materialWorld, SignedMetalLabWriterKind kind) {
        if (!SignedMetalLabGameProbe.enabled() || !this.commands.hasSignedMetalLabFrame() || this.frame.refused()) return;
        String predicate = !ownerCurrent ? "OWNER_CURRENT" : !depthMatches ? "PASS_DEPTH"
                : !materialWorld ? "MATERIAL_WORLD" : "WRITER_KIND";
        com.metallum.Metallum.LOGGER.info("SIGNED_METAL_GAME_PRIMARY_CONTRACT_DETAIL submit={} "
                + "first_predicate={} owner_current={} depth_matches={} depth_missing={} material_world={} "
                + "writer_kind={} pass_order=PRIMARY_ENCODER_BEFORE_MRT context={} qualified=false",
                this.commands.currentSubmitIndex(), predicate, ownerCurrent, depthMatches, depthMissing,
                materialWorld, kind, this.commands.signedMetalLabPrimaryPassContext());
    }

    /** After the first actual Geometry bindDrawState and before its draw callback. */
    private boolean attachFirstProducer(MetalRenderPass actualProducerPass) {
        try {
            return attachFirstProducerChecked(actualProducerPass);
        } catch (RuntimeException revokedSource) {
            // Atlas/ring/world revocation must retain the point draw already bound to the MRT.
            // checkDrawInputs cancels this frame; the next encoder detaches the ignored sidecars.
            return false;
        }
    }

    private boolean attachFirstProducerChecked(MetalRenderPass actualProducerPass) {
        if (!current() || actualProducerPass == null || !actualProducerPass.isSignedMetalLabGeometryProducer()
                || !this.device.captureSignedMetalLabBoundInputs(this.inputs, actualProducerPass)) return false;
        long offset = SignedMetalLabPacketLayout.offset(this.commands.currentSubmitIndex());
        MemorySegment commandBuffer = this.commands.commandBuffer().handle();
        MemorySegment writable = this.frame.reserveParameterContents(commandBuffer, this.parametersHandle, offset);
        if (MetalNativeBridge.isNullHandle(writable)) return false;
        if (!this.inputs.writeRasterPacket(this.raster, this.admission.emittedMapping(), writable, this.width, this.height)
                || !this.frame.attachSource(this.parametersHandle, offset)) {
            // Never cancel via frame's previous-CB handle after a failed new begin.
            SignedMetalLabNative.cancelFrame(commandBuffer);
            return false;
        }
        return true;
    }

    @Override public void close() {
        RenderSystem.assertOnRenderThread();
        if (this.closed) return;
        this.closed = true;
        // Cancel only the currently installed frame; a reused controller may hold an older CB handle.
        this.commands.cancelSignedMetalLabFrame(this.frame, "OWNER_CLOSE");
        this.device.queueResourceRelease(this.owner);
        // MainTarget and persistent ring owners retain their existing destruction responsibilities.
        // Native frames/leases pin owner/sidecars/parameters through GPU completion after release.
    }
}
