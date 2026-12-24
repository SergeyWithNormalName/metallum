package com.metallum.client.metal.render;

import com.metallum.client.hdr.MetallumMaterialPreflightGate;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.bridge.SignedMetalLabNative;
import com.metallum.client.metal.render.mtl.MTLRenderCommandEncoder;
import java.lang.foreign.MemorySegment;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/** Opt-in renderer controller. One reusable controller per explicitly attested generation.
 * Owner/parameter/source resources are borrowed from persistent generation owners, never allocated
 * here. The resourceAuthority callback must compare the captured world, geometry buffer generation,
 * block/chest atlas handles, render mode and device against the actual bound resources. It must
 * retain those resources under existing deferred destruction; a boolean supplied once is insufficient.
 * Geometry-producing draws now require the concrete boundInputs constructor; the older callback
 * constructor cannot admit them. No constructor permits general dielectric/water capture.
 */
final class SignedMetalLabFrame {
    private final MetalDevice device;
    private final MemorySegment owner;
    private final LongSupplier sourceEpoch;
    private final BooleanSupplier resourceAuthority;
    private BooleanSupplier coverageAuthority = () -> true;
    private Predicate<MetalRenderPass> firstProducer = pass -> false;
    private SignedMetalLabBoundInputs boundInputs;
    private MemorySegment commandBuffer = MemorySegment.NULL;
    private MemorySegment scene = MemorySegment.NULL;
    private MemorySegment depth = MemorySegment.NULL;
    private MemorySegment parameters = MemorySegment.NULL;
    private long parameterOffset, capturedSourceEpoch, rendererGeneration, materialEpoch;
    private int passes;
    private boolean refused, sealed, writer, refusalReported, resolveReported;
    private final Runnable beforeDraw = this::beforeDraw;
    private final Runnable beforeClear = () -> cancel("CLEAR_DRAW");

    SignedMetalLabFrame(MetalDevice device, MemorySegment owner, LongSupplier sourceEpoch,
                       BooleanSupplier resourceAuthority) {
        if (!SignedMetalLabNative.requested() || MetalNativeBridge.isNullHandle(owner))
            throw new IllegalArgumentException("signed metal lab owner is unavailable");
        this.device = device; this.owner = owner;
        this.sourceEpoch = java.util.Objects.requireNonNull(sourceEpoch);
        this.resourceAuthority = java.util.Objects.requireNonNull(resourceAuthority);
    }

    SignedMetalLabFrame(MetalDevice device, MemorySegment owner, SignedMetalLabBoundInputs boundInputs) {
        this(device, owner, boundInputs, () -> true);
    }

    SignedMetalLabFrame(MetalDevice device, MemorySegment owner, SignedMetalLabBoundInputs boundInputs,
                       BooleanSupplier generationAuthority) {
        this(device, owner, java.util.Objects.requireNonNull(boundInputs)::sourceEpoch,
                () -> boundInputs.current() && generationAuthority.getAsBoolean());
        this.boundInputs = boundInputs;
        this.coverageAuthority = java.util.Objects.requireNonNull(generationAuthority);
    }

    void firstProducer(Predicate<MetalRenderPass> capture) {
        this.firstProducer = java.util.Objects.requireNonNull(capture);
    }

    void checkDrawInputs(MetalRenderPass pass, SignedMetalLabWriterKind kind) {
        try {
            checkDrawInputsChecked(pass, kind);
        } catch (RuntimeException revokedSource) {
            cancel("DRAW_INPUT_EXCEPTION");
        }
    }

    private void checkDrawInputsChecked(MetalRenderPass pass, SignedMetalLabWriterKind kind) {
        if (!coverageCurrent()) { cancel("DRAW_COVERAGE_CURRENT"); return; }
        if (kind == null || kind == SignedMetalLabWriterKind.NONE) { cancel("DRAW_WRITER_KIND"); return; }
        if (kind == SignedMetalLabWriterKind.GEOMETRY_NEUTRAL_METAL) {
            // Called after actual bindings, before any native draw. Prefix sky/clear passes never
            // acquire a source lease or publish a packet. A failed attach only cancels correction;
            // this preflighted four-attachment PSO still renders the ordinary point scene.
            if (capturedSourceEpoch == 0 && !firstProducer.test(pass)) { cancel("FIRST_PRODUCER_ATTACH"); return; }
            if (!sourceCurrent()) { cancel("PRODUCER_SOURCE_CURRENT"); return; }
            if (this.boundInputs == null || !this.boundInputs.checkProducerDraw(pass)) cancel("PRODUCER_BINDINGS");
        } else if (capturedSourceEpoch > 0 && !sourceCurrent()) cancel("ZERO_WRITER_SOURCE_CURRENT");
    }

    /** Acquire a native160-byte lease before touching this ring slot. The generation owner passes
     * only the returned contents to SignedMetalLabRasterParams.write, then attaches the source. No frame
     * buffer allocation occurs. It must commit cancelled command buffers to retire their leases.
     */
    MemorySegment reserveParameterContents(MemorySegment commands, MemorySegment persistentParameters, long offset) {
        if (!activeFor(commands) || !coverageCurrent() || capturedSourceEpoch != 0 || passes == 0
                || this.boundInputs == null || !resourceAuthority.getAsBoolean()
                || !this.boundInputs.parameterRangeIndependent(persistentParameters, offset)) return MemorySegment.NULL;
        return SignedMetalLabNative.reserveParameterContents(owner, commands, persistentParameters, offset, sourceEpoch.getAsLong());
    }

    /** Start coverage before sky/clear. Native pins the sidecars/scene without parameters and
     * cannot dispatch a resolve until the separately acquired Geometry lease joins this frame. */
    boolean beginCoverage(MemorySegment commands, MemorySegment scene, MemorySegment depth) {
        if (!SignedMetalLabNative.requested() || !coverageAuthority.getAsBoolean()
                || MetalNativeBridge.isNullHandle(commands) || MetalNativeBridge.isNullHandle(scene)
                || MetalNativeBridge.isNullHandle(depth)) return false;
        long generation = device.rendererGenerationIdForPresentation();
        if (!SignedMetalLabNative.beginCoverage(owner, commands, scene, depth, generation)) return false;
        this.commandBuffer = commands; this.scene = scene; this.depth = depth;
        this.parameters = MemorySegment.NULL; this.parameterOffset = 0; this.capturedSourceEpoch = 0;
        this.rendererGeneration = generation; this.materialEpoch = MetallumMaterialPreflightGate.epoch();
        this.passes = 0; this.refused = false; this.sealed = false; this.writer = false;
        return true;
    }

    boolean attachSource(MemorySegment persistentParameters, long offset) {
        if (!coverageCurrent() || passes == 0 || capturedSourceEpoch != 0 || this.boundInputs == null
                || !this.boundInputs.packetWritten() || !resourceAuthority.getAsBoolean()
                || sourceEpoch.getAsLong() <= 0 || MetalNativeBridge.isNullHandle(persistentParameters)
                || offset < 0 || offset % 16 != 0) return false;
        this.parameters = persistentParameters; this.parameterOffset = offset;
        this.capturedSourceEpoch = sourceEpoch.getAsLong();
        return sourceCurrent();
    }

    boolean targets(MemorySegment color) { return MetalPipelineSupport.sameHandle(scene, color); }
    boolean activeFor(MemorySegment commands) {
        return !MetalNativeBridge.isNullHandle(commandBuffer)
                && MetalPipelineSupport.sameHandle(commandBuffer, commands);
    }
    boolean sealed() { return sealed; }
    boolean refused() { return refused; }
    boolean touches(MemorySegment texture) {
        return targets(texture) || MetalPipelineSupport.sameHandle(depth,texture);
    }
    boolean matchesDepth(MemorySegment texture) { return MetalPipelineSupport.sameHandle(depth, texture); }
    void outsideWrite(MemorySegment texture, String writeSite) {
        if (!touches(texture)) return;
        String destination = targets(texture) ? "SCENE" : "DEPTH";
        if (sealed) {
            cancel("OUTSIDE_WRITE_AFTER_SEAL", writeSite, destination);
            throw new IllegalStateException("signed metal lab scene/depth mutation after native HDR seal");
        }
        if (passes > 0) cancel("OUTSIDE_SCENE_OR_DEPTH_WRITE", writeSite, destination);
    }
    private boolean coverageCurrent() {
        return !refused && coverageAuthority.getAsBoolean()
                && rendererGeneration == device.rendererGenerationIdForPresentation()
                && materialEpoch == MetallumMaterialPreflightGate.epoch();
    }
    private boolean sourceCurrent() {
        try {
            return coverageCurrent() && capturedSourceEpoch > 0 && sourceEpoch.getAsLong() == capturedSourceEpoch
                    && resourceAuthority.getAsBoolean() && this.boundInputs != null && this.boundInputs.packetWritten();
        } catch (RuntimeException revokedSource) { return false; }
    }
    private boolean current() {
        return coverageCurrent() && (capturedSourceEpoch == 0 || sourceCurrent());
    }
    void bindWriter(boolean writer) { this.writer = writer; if (!writer) cancel("WRITER_NOT_COVERING"); }
    private void beforeDraw() {
        if (sealed) {
            cancel("DRAW_AFTER_SEAL");
            throw new IllegalStateException("signed metal lab covering draw after native HDR seal");
        }
        if (!writer || !current()) cancel("BEFORE_DRAW_CURRENT");
    }
    void cancel(String reason) {
        cancel(reason, "NONE", "NONE");
    }
    private void cancel(String reason, String writeSite, String destination) {
        if (!refused && SignedMetalLabGameProbe.enabled()
                && (!refusalReported || this.device.signedMetalLabSubmitIndex() % 60 == 0)) {
            com.metallum.Metallum.LOGGER.info("SIGNED_METAL_GAME_FRAME refused=true submit={} passes={} source={} "
                    + "packet_written={} sealed={} writer={} reason={} input_detail={} write_site={} "
                    + "destination={} material_world_pass={} qualified=false",
                    this.device.signedMetalLabSubmitIndex(), passes, capturedSourceEpoch,
                    this.boundInputs != null && this.boundInputs.packetWritten(), sealed, writer, reason,
                    this.boundInputs == null || capturedSourceEpoch == 0
                            ? "NO_CAPTURED_SOURCE" : this.boundInputs.refusalDetail(), writeSite, destination,
                    this.device.isMaterialWorldPassActive());
            refusalReported = true;
        }
        refused = true;
        if (!MetalNativeBridge.isNullHandle(commandBuffer)) SignedMetalLabNative.cancelFrame(commandBuffer);
    }

    MTLRenderCommandEncoder makeEncoder(MemorySegment commands, MemorySegment color, MemorySegment auxiliary,
            MemorySegment depth, int width, int height, int load, float r, float g, float b, float a,
            int clearAuxiliary, int clearDepth, double depthValue, int timingStage) {
        if (sealed) {
            cancel("ENCODER_AFTER_SEAL");
            throw new IllegalStateException("signed metal lab world pass after native HDR seal");
        }
        if (!activeFor(commands) || !targets(color) || !MetalPipelineSupport.sameHandle(this.depth, depth)
                || sealed || !current()) { cancel("ENCODER_CONTRACT"); return null; }
        MemorySegment handle = SignedMetalLabNative.makeRenderEncoder(commands,color,auxiliary,depth,owner,
                width,height,load,r,g,b,a,clearAuxiliary,clearDepth,depthValue,timingStage,passes == 0 ? 1 : 0);
        if (MetalNativeBridge.isNullHandle(handle)) { cancel("NATIVE_ENCODER"); return null; }
        passes++;
        return MTLRenderCommandEncoder.signedMetalLab(handle,beforeDraw,beforeClear);
    }

    /** A lab caller must close raster encoders and choose the native actual-HDR path immediately
     * after this call. Any generic texture read/copied scene cancels the pending correction.
     * This seals only; native encodeActualHdrWorldEffects performs the two ordered dispatches.
     */
    boolean sealBeforeNativeHdr(int sourceEncoding, int outputMode) {
        if (sealed || passes == 0 || !sourceCurrent()) { cancel("HDR_SEAL_PRECONDITION"); return false; }
        sealed = true;
        if (!SignedMetalLabNative.prepareBeforeHdr(owner,commandBuffer,scene,depth,parameters,
                parameterOffset,SignedMetalLabNative.CERTIFIED_CONTRACT,sourceEncoding,outputMode,capturedSourceEpoch)) {
            cancel("NATIVE_HDR_PREPARE"); return false;
        }
        return true;
    }

    /** Native ownership stays pinned through the same normal CB completion after Java detaches.
     * Success closes coverage at the known world→hand boundary; later HDR cannot repeat it. */
    boolean resolveBeforeHand(MemorySegment fence) {
        if (!sealed || !sourceCurrent()) { cancel("PRE_HAND_SOURCE_CURRENT"); return false; }
        if (!SignedMetalLabNative.resolveBeforeHand(owner,commandBuffer,scene,depth,fence,capturedSourceEpoch)) {
            cancel("PRE_HAND_NATIVE_RESOLVE"); return false;
        }
        if (SignedMetalLabGameProbe.enabled() && (!resolveReported || this.device.signedMetalLabSubmitIndex() % 60 == 0)) {
            com.metallum.Metallum.LOGGER.info("SIGNED_METAL_GAME_PRE_HAND encoded=true submit={} passes={} source={} "
                    + "packet_written=true sealed=true qualified=false", this.device.signedMetalLabSubmitIndex(), passes, capturedSourceEpoch);
            resolveReported = true;
        }
        return true;
    }
}
