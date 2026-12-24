package com.metallum.client.metal.render.bridge;

import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime;

/** Additive signed roughness ABI for Geometry-mode startup. Missing symbols refuse cleanly.
 * Native contract bits are caller obligations, not evidence that coverage or authority exists.
 */
public final class SignedMetalLabNative {
    public static final int CERTIFIED_CONTRACT=127;
    // Geometry is the persisted user-facing opt-in. Native tier, formats, source coverage,
    // allocations and frame lifetime are still admitted independently at the actual boundaries.
    private static final boolean REQUESTED = GeometryReflectionRuntime.layoutEnabled();
    private SignedMetalLabNative() {}
    public static boolean requested(){return REQUESTED;}
    private static MethodHandle link(String suffix,FunctionDescriptor descriptor){
        MemorySegment symbol=MetalNativeBridge.optionalMetalDeltaLabSymbol("metallum_metal_delta_lab_"+suffix);
        return symbol.equals(MemorySegment.NULL)?null:Linker.nativeLinker().downcallHandle(symbol,descriptor);
    }
    private static final class Calls {
        static final MethodHandle PRIMARY_SUPPORT=link("supports_primary_scene",FunctionDescriptor.of(ValueLayout.JAVA_INT,ValueLayout.ADDRESS));
        static final MethodHandle COVERAGE=link("begin_coverage_v5",FunctionDescriptor.of(ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,ValueLayout.ADDRESS,ValueLayout.ADDRESS,ValueLayout.ADDRESS,ValueLayout.JAVA_LONG));
        static final MethodHandle CREATE=link("create_owner",FunctionDescriptor.of(ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,ValueLayout.ADDRESS,ValueLayout.ADDRESS,ValueLayout.JAVA_INT,ValueLayout.JAVA_INT,ValueLayout.JAVA_INT));
        static final MethodHandle CREATE_BUILTIN=link("create_builtin_owner_v5",FunctionDescriptor.of(ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,ValueLayout.JAVA_INT,ValueLayout.JAVA_INT,ValueLayout.JAVA_INT));
        static final MethodHandle FORMATS=link("set_attachment_formats",FunctionDescriptor.of(ValueLayout.JAVA_INT,ValueLayout.ADDRESS));
        static final MethodHandle RENDER=link("make_render_encoder",FunctionDescriptor.of(ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,ValueLayout.ADDRESS,ValueLayout.ADDRESS,ValueLayout.ADDRESS,ValueLayout.ADDRESS,
                ValueLayout.JAVA_DOUBLE,ValueLayout.JAVA_DOUBLE,ValueLayout.JAVA_INT,
                ValueLayout.JAVA_FLOAT,ValueLayout.JAVA_FLOAT,ValueLayout.JAVA_FLOAT,ValueLayout.JAVA_FLOAT,
                ValueLayout.JAVA_INT,ValueLayout.JAVA_INT,ValueLayout.JAVA_DOUBLE,ValueLayout.JAVA_INT,ValueLayout.JAVA_INT));
        static final MethodHandle RESERVE=link("reserve_parameters_v4",FunctionDescriptor.of(ValueLayout.ADDRESS,
                ValueLayout.ADDRESS,ValueLayout.ADDRESS,ValueLayout.ADDRESS,ValueLayout.JAVA_LONG,ValueLayout.JAVA_LONG));
        static final MethodHandle PREPARE=link("prepare_before_hdr_v4",FunctionDescriptor.of(ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,ValueLayout.ADDRESS,ValueLayout.ADDRESS,ValueLayout.ADDRESS,ValueLayout.ADDRESS,
                ValueLayout.JAVA_LONG,ValueLayout.JAVA_INT,ValueLayout.JAVA_INT,ValueLayout.JAVA_INT,ValueLayout.JAVA_LONG));
        static final MethodHandle CANCEL=link("cancel_frame",FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
        static final MethodHandle RESOLVE_BEFORE_HAND=link("resolve_before_hand_v1",FunctionDescriptor.of(ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,ValueLayout.ADDRESS,ValueLayout.ADDRESS,ValueLayout.ADDRESS,ValueLayout.ADDRESS,ValueLayout.JAVA_LONG));
    }
    /** Cold allocator capability query. Missing current native ABI or unsupported read/write
     * tier keeps the original primary allocation; it never creates an owner or a texture.
     */
    public static boolean supportsPrimaryScene(MemorySegment device) {
        if (!REQUESTED || device.equals(MemorySegment.NULL) || Calls.PRIMARY_SUPPORT == null) return false;
        try { return (int) Calls.PRIMARY_SUPPORT.invokeExact(device) == 1; }
        catch (Throwable failure) { throw new IllegalStateException("signed metal lab primary capability ABI", failure); }
    }
    public static boolean beginCoverage(MemorySegment owner, MemorySegment commands, MemorySegment scene,
                                        MemorySegment depth, long generationEpoch) {
        if (!REQUESTED || generationEpoch <= 0 || Calls.COVERAGE == null) return false;
        try { return (int) Calls.COVERAGE.invokeExact(owner, commands, scene, depth, generationEpoch) == 1; }
        catch (Throwable failure) { throw new IllegalStateException("signed metal lab coverage ABI", failure); }
    }
    public static boolean phasedCoverageAvailable() {
        return REQUESTED && Calls.COVERAGE != null && Calls.RENDER != null && Calls.FORMATS != null
                && Calls.RESERVE != null && Calls.PREPARE != null && Calls.CANCEL != null
                && Calls.RESOLVE_BEFORE_HAND != null;
    }
    public static MemorySegment createBuiltinOwner(MemorySegment queue, int width, int height, int certificate) {
        if (!phasedCoverageAvailable() || certificate != CERTIFIED_CONTRACT || Calls.CREATE_BUILTIN == null)
            return MemorySegment.NULL;
        try { return (MemorySegment) Calls.CREATE_BUILTIN.invokeExact(queue, width, height, certificate); }
        catch (Throwable failure) { throw new IllegalStateException("signed metal lab builtin owner ABI", failure); }
    }
    public static MemorySegment createOwner(MemorySegment queue,MemorySegment filter,MemorySegment replace,int width,int height,int certificate){
        if(!phasedCoverageAvailable()||certificate!=CERTIFIED_CONTRACT||Calls.CREATE==null)return MemorySegment.NULL;
        try{return (MemorySegment)Calls.CREATE.invokeExact(queue,filter,replace,width,height,certificate);}
        catch(Throwable failure){throw new IllegalStateException("signed metal lab create ABI",failure);}
    }
    public static boolean setAttachmentFormats(MemorySegment descriptor){
        if(!REQUESTED||Calls.FORMATS==null)return false;
        try{return (int)Calls.FORMATS.invokeExact(descriptor)==1;}
        catch(Throwable failure){throw new IllegalStateException("signed metal lab format ABI",failure);}
    }
    public static MemorySegment makeRenderEncoder(MemorySegment commandBuffer,MemorySegment color,MemorySegment auxiliary,
            MemorySegment depth,MemorySegment owner,double width,double height,int load,float r,float g,float b,float a,
            int clearAuxiliary,int clearDepth,double depthValue,int timingStage,int clearSidecars){
        if(!REQUESTED||Calls.RENDER==null)return MemorySegment.NULL;
        try{return (MemorySegment)Calls.RENDER.invokeExact(commandBuffer,color,auxiliary,depth,owner,width,height,load,
                r,g,b,a,clearAuxiliary,clearDepth,depthValue,timingStage,clearSidecars);}
        catch(Throwable failure){throw new IllegalStateException("signed metal lab render ABI",failure);}
    }
    /** Reserve BEFORE the only CPU packet write. Returned160-byte contents stay immutable until
     * command-buffer completion; do not obtain/write the original buffer slice first. Failure
     * leaves the prior in-flight slot untouched. Even cancelled lab frames submit for retirement.
     */
    public static MemorySegment reserveParameterContents(MemorySegment owner,MemorySegment commandBuffer,
            MemorySegment persistentParameters,long offset,long sourceEpoch) {
        if(!REQUESTED||offset<0||offset%16!=0||sourceEpoch<=0||Calls.RESERVE==null||Calls.PREPARE==null)
            return MemorySegment.NULL;
        try {
            MemorySegment address=(MemorySegment)Calls.RESERVE.invokeExact(owner,commandBuffer,persistentParameters,offset,sourceEpoch);
            return address.equals(MemorySegment.NULL)?MemorySegment.NULL:address.reinterpret(160);
        } catch(Throwable failure){throw new IllegalStateException("signed metal lab parameter reserve ABI",failure);}
    }
    public static boolean prepareBeforeHdr(MemorySegment owner,MemorySegment commandBuffer,MemorySegment scene,
            MemorySegment depth,MemorySegment persistentParameters,long offset,int certificate,int sourceEncoding,int outputMode,long sourceEpoch){
        if(!REQUESTED||certificate!=CERTIFIED_CONTRACT||sourceEncoding!=2||(outputMode!=1&&outputMode!=2)||sourceEpoch<=0||Calls.PREPARE==null)return false;
        try{return (int)Calls.PREPARE.invokeExact(owner,commandBuffer,scene,depth,persistentParameters,offset,certificate,sourceEncoding,outputMode,sourceEpoch)==1;}
        catch(Throwable failure){throw new IllegalStateException("signed metal lab prepare ABI",failure);}
    }
    public static void cancelFrame(MemorySegment commandBuffer){
        if(!REQUESTED||Calls.CANCEL==null)return;
        try{Calls.CANCEL.invokeExact(commandBuffer);}
        catch(Throwable failure){throw new IllegalStateException("signed metal lab cancel ABI",failure);}
    }
    /** Additive ABI; no symbol means point fallback. Uses the already prepared frame/lease,
     * live world depth and existing fence before the original hand-depth clear. No allocation. */
    public static boolean resolveBeforeHand(MemorySegment owner, MemorySegment commands, MemorySegment scene,
            MemorySegment depth, MemorySegment fence, long sourceEpoch) {
        if (!REQUESTED || sourceEpoch <= 0 || Calls.RESOLVE_BEFORE_HAND == null) return false;
        try { return (int) Calls.RESOLVE_BEFORE_HAND.invokeExact(owner, commands, scene, depth, fence, sourceEpoch) == 1; }
        catch (Throwable failure) { throw new IllegalStateException("signed metal lab pre-hand resolve ABI", failure); }
    }
}
