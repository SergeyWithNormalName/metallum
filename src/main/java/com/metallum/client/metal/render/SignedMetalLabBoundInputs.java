package com.metallum.client.metal.render;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;

/** Reusable SOURCE_ONLY narrow authority adapter. No ordinary installer. The explicit lab frame
 * routes every actual producer draw through checkProducerDraw after bindDrawState.
 * Capture after actual descriptors are selected and frame light/voxel preparation completes,
 * before the first native MRT draw. EVERY attested Geometry producer draw (including clean state
 * and indirect draws) calls checkProducerDraw after bindDrawState; every draw and seal calls
 * current. Zero-only covering variants need no Sodium Globals. Producer/zero classification is
 * carried from the exact successful compile module; CURRENT codegen still needs qualification.
 * Existing ring/backing owners must keep these source bytes immutable through GPU completion.
 * CPU bytes checked at encoding cannot by themselves prove that future writes are absent.
 */
final class SignedMetalLabBoundInputs {
    private final int[] globalsWords = new int[128 / 4];
    private final int[] voxelWords = new int[256 / 4];
    private GeometryReflectionGpuResources geometry;
    private GeometryReflectionGpuResources.CapturedSource geometrySource;
    private LocalVoxelShadowGpuResources voxels;
    private LocalVoxelShadowGpuResources.SignedMetalParams voxelSource;
    private MetalCommandEncoder commands;
    private MetalGpuBuffer globalsBuffer;
    private MemorySegment globalsHandle = MemorySegment.NULL;
    private long globalsOffset, globalsLength;
    private ByteBuffer globalsContents;
    private MetalGpuTextureView blockView;
    private MetalGpuSampler blockSampler;
    private MemorySegment blockHandle = MemorySegment.NULL, samplerHandle = MemorySegment.NULL;
    private boolean ready, packetWritten;
    private String refusalDetail = "NONE";

    /** Diagnostic only: called at the same existing short-circuit predicates. No extra reads. */
    private boolean require(boolean accepted, String detail) {
        if (!accepted) this.refusalDetail = detail;
        return accepted;
    }

    String refusalDetail() { return this.refusalDetail; }

    boolean capture(GeometryReflectionGpuResources geometry, LocalVoxelShadowGpuResources voxels,
                    MetalCommandEncoder commands, MetalRenderPass actualProducerPass) {
        this.ready = false; this.packetWritten = false; this.refusalDetail = "NONE";
        if (geometry == null || voxels == null || commands == null || actualProducerPass == null) return false;
        var source = geometry.prepareForSignedMetalLab(commands);
        var params = voxels.captureSignedMetalParams(commands.currentSubmitIndex());
        if (source == null || params == null || !snapshot(params.contents(), voxelWords, true)) return false;
        this.geometry = geometry; this.geometrySource = source;
        this.voxels = voxels; this.voxelSource = params; this.commands = commands;
        if (!actualProducerPass.checkSignedMetalBoundInputs(this, true)) return false;
        this.ready = true;
        if (!current()) { this.ready = false; return false; }
        return true;
    }

    boolean accept(GpuBufferSlice globals, MetalGpuTextureView view, MetalGpuSampler sampler, boolean capture) {
        if (!(globals.buffer() instanceof MetalGpuBuffer buffer) || buffer.isClosed()
                || !buffer.hasCpuVisibleStorage() || globals.offset() < 0 || globals.length() < 128
                || globals.offset() > buffer.size() || globals.length() > buffer.size() - globals.offset()
                || view.isClosed() || view.texture().isClosed() || sampler.isClosed()) return require(false, "BINDING_STORAGE_OR_LIFETIME");
        var handle = buffer.nativeHandle();
        var contents = buffer.sliceStorage(globals.offset(), 128);
        for (int at = 0; at < 128; at += 4) if (!Float.isFinite(contents.getFloat(at))) return require(false, "GLOBALS_NONFINITE");
        if (capture) {
            if (!snapshot(contents, globalsWords, true)) return false;
            this.globalsBuffer = buffer; this.globalsHandle = handle;
            this.globalsOffset = globals.offset(); this.globalsLength = globals.length();
            this.globalsContents = contents;
            this.blockView = view; this.blockSampler = sampler;
            this.blockHandle = view.nativeHandle(); this.samplerHandle = sampler.nativeHandle();
            return true;
        }
        return require(this.ready, "NOT_READY") && require(buffer == this.globalsBuffer, "GLOBALS_OBJECT")
                && require(globals.offset() == this.globalsOffset, "GLOBALS_OFFSET")
                && require(globals.length() == this.globalsLength, "GLOBALS_LENGTH")
                && require(MetalPipelineSupport.sameHandle(handle, this.globalsHandle), "GLOBALS_HANDLE")
                && require(view == this.blockView, "BLOCK_VIEW_OBJECT") && require(sampler == this.blockSampler, "BLOCK_SAMPLER_OBJECT")
                && require(MetalPipelineSupport.sameHandle(view.nativeHandle(), this.blockHandle), "BLOCK_VIEW_HANDLE")
                && require(MetalPipelineSupport.sameHandle(sampler.nativeHandle(), this.samplerHandle), "BLOCK_SAMPLER_HANDLE")
                && require(snapshot(contents, globalsWords, false), "DRAW_GLOBALS_BYTES");
    }

    boolean checkProducerDraw(MetalRenderPass actualProducerPass) {
        if (!current() || !require(actualProducerPass != null, "PRODUCER_PASS_MISSING")) return false;
        this.geometry.noteCapturedSourceUse(this.geometrySource, this.commands);
        return require(actualProducerPass.checkSignedMetalBoundInputs(this, false),
                this.refusalDetail.equals("NONE") ? "PRODUCER_DESCRIPTOR_CONTRACT" : this.refusalDetail);
    }

    boolean current() {
        return require(this.ready, "NOT_READY")
                && require(this.geometry.hasCapturedSource(this.geometrySource, this.commands), "GEOMETRY_SOURCE")
                && require(this.voxels.hasSignedMetalParams(this.voxelSource, this.commands.currentSubmitIndex()), "VOXEL_SOURCE")
                && require(!this.globalsBuffer.isClosed(), "GLOBALS_CLOSED")
                && require(MetalPipelineSupport.sameHandle(this.globalsBuffer.nativeHandle(), this.globalsHandle), "GLOBALS_HANDLE")
                && require(snapshot(this.globalsContents, this.globalsWords, false), "CAPTURED_GLOBALS_BYTES")
                && require(snapshot(this.voxelSource.contents(), this.voxelWords, false), "VOXEL_BYTES")
                && require(!this.blockView.isClosed(), "BLOCK_VIEW_CLOSED")
                && require(!this.blockView.texture().isClosed(), "BLOCK_TEXTURE_CLOSED")
                && require(!this.blockSampler.isClosed(), "BLOCK_SAMPLER_CLOSED")
                && require(MetalPipelineSupport.sameHandle(this.blockView.nativeHandle(), this.blockHandle), "BLOCK_VIEW_HANDLE")
                && require(MetalPipelineSupport.sameHandle(this.blockSampler.nativeHandle(), this.samplerHandle), "BLOCK_SAMPLER_HANDLE");
    }

    /** BEFORE native reserve clears the packet: protect the WHOLE bound Globals slice, not only
     * its projection/model-view prefix, and the complete256B voxel packet. Handle equality alone
     * cannot rule out two buffer objects sharing a CPU allocation. Contents are inspected only as
     * addresses here; no memory is written. Missing/overflow/private contents conservatively refuse.
     */
    boolean parameterRangeIndependent(MemorySegment parameters, long offset) {
        if (!current() || parameters == null || parameters.equals(MemorySegment.NULL)
                || offset < 0 || offset > Long.MAX_VALUE - 160) return false;
        MemorySegment contents = com.metallum.client.metal.render.bridge.MetalNativeBridge.metallum_get_buffer_contents(parameters);
        if (contents.equals(MemorySegment.NULL)) return false;
        long start;
        try { start = Math.addExact(contents.address(), offset); }
        catch (ArithmeticException overflow) { return false; }
        return disjoint(start, 160, this.globalsContents, this.globalsLength)
                && disjoint(start, 160, this.voxelSource.contents(), 256);
    }

    private static boolean disjoint(long destination, long bytes, ByteBuffer source, long sourceBytes) {
        long sourceStart = MemorySegment.ofBuffer(source).address() - source.position();
        if (destination < 0 || destination > Long.MAX_VALUE - bytes || sourceStart < 0
                || sourceBytes < 0 || sourceStart > Long.MAX_VALUE - sourceBytes) return false;
        return destination >= sourceStart + sourceBytes || sourceStart >= destination + bytes;
    }

    long sourceEpoch() { return this.ready ? this.geometrySource.generation() : 0; }
    boolean packetWritten() { return this.packetWritten; }

    /** The destination must be the successful v4 BEFORE-write reservation's160-byte contents.
     * Returning false never permits writing/reusing another in-flight slot. Caller cancels and
     * commits that CB for retirement. No readback, Arena, MTLBuffer or texture is allocated here.
     */
    boolean writeRasterPacket(SignedMetalLabRasterParams writer,
                              SignedMetalLabRasterParams.EmittedClipMapping attestedMapping,
                              MemorySegment reservedContents, int width, int height) {
        if (!current() || this.packetWritten || writer == null || reservedContents == null
                || reservedContents.equals(MemorySegment.NULL) || reservedContents.byteSize() != 160) return false;
        ByteBuffer destination = reservedContents.asByteBuffer().order(java.nio.ByteOrder.nativeOrder());
        if (!writer.write(this.globalsContents, 0, this.voxelSource.contents(), 0, attestedMapping,
                destination, 0, width, height, sourceEpoch(), true)) return false;
        this.packetWritten = true;
        return true;
    }

    private static boolean snapshot(ByteBuffer contents, int[] words, boolean capture) {
        if (contents == null || !contents.isDirect()
                || contents.order() != java.nio.ByteOrder.nativeOrder() || contents.limit() < words.length * 4) return false;
        for (int at = 0; at < words.length; at++) {
            int word = contents.getInt(at * 4);
            if (capture) words[at] = word;
            else if (word != words[at]) return false;
        }
        return true;
    }
}
