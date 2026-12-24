package com.metallum.client.metal.render;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.joml.Matrix4f;

/** Reusable SOURCE_ONLY packet adapter. No ordinary caller. Source buffers must be the immutable
 * CPU-visible slices actually bound as Sodium u_Globals and VoxelShadow parameters for this draw.
 * A private GPU buffer, FrameState camera projection, or scalar depth approximation is not a source.
 * The lab preflight must attest the CURRENT emitted vertex entry and select its exact mapping.
 * Compiler options or a stale shader dump do not qualify this mapping.
 */
public final class SignedMetalLabRasterParams {
    static final int BYTES = 160;
    public enum EmittedClipMapping {
        METAL_DEPTH_UNCHANGED_Y_UNCHANGED(false,false),
        METAL_DEPTH_UNCHANGED_Y_NEGATED(true,false),
        GL_DEPTH_TO_METAL_Y_UNCHANGED(false,true),
        GL_DEPTH_TO_METAL_Y_NEGATED(true,true);
        final boolean flipY, remapDepth;
        EmittedClipMapping(boolean flipY, boolean remapDepth) { this.flipY=flipY; this.remapDepth=remapDepth; }
    }
    // Allocated once with the generation owner, never per frame/draw.
    private final Matrix4f raster = new Matrix4f();
    private final Matrix4f inverse = new Matrix4f();

    boolean write(ByteBuffer actualGlobals, int projectionOffset, ByteBuffer actualVoxelParams,
                  int voxelMatrixOffset, EmittedClipMapping attestedMapping,
                  ByteBuffer persistentDestination, int destinationOffset, int width, int height,
                  long capturedSourceEpoch, boolean qualified) {
        if (attestedMapping == null || capturedSourceEpoch <= 0 || width <= 0 || height <= 0
                || width > 8192 || height > 8192 || destinationOffset < 0 || destinationOffset % 16 != 0
                || !range(actualGlobals,projectionOffset,64) || !range(actualVoxelParams,voxelMatrixOffset,64)
                || !range(persistentDestination,destinationOffset,BYTES) || persistentDestination.isReadOnly()
                || overlaps(actualGlobals,projectionOffset,64,persistentDestination,destinationOffset,BYTES)
                || overlaps(actualVoxelParams,voxelMatrixOffset,64,persistentDestination,destinationOffset,BYTES)) return false;
        for (int offset=0;offset<64;offset+=4) {
            if (!Float.isFinite(actualGlobals.getFloat(projectionOffset+offset))
                    || !Float.isFinite(actualVoxelParams.getFloat(voxelMatrixOffset+offset))) return false;
        }
        readMatrix(raster,actualGlobals,projectionOffset);
        // These rows reproduce transformations emitted AFTER the actual P * viewPosition.
        // Bobbing/portal transforms and jitter already present in P are retained exactly.
        if (attestedMapping.flipY) {
            raster.m01(-raster.m01()); raster.m11(-raster.m11());
            raster.m21(-raster.m21()); raster.m31(-raster.m31());
        }
        if (attestedMapping.remapDepth) {
            raster.m02((raster.m02()+raster.m03())*.5f);
            raster.m12((raster.m12()+raster.m13())*.5f);
            raster.m22((raster.m22()+raster.m23())*.5f);
            raster.m32((raster.m32()+raster.m33())*.5f);
        }
        float determinant=raster.determinant();
        if (!Float.isFinite(determinant) || Math.abs(determinant)<1.0e-20f) return false;
        inverse.set(raster).invert();
        if (!inverse.isFinite()) return false;
        // No partial packet publication on failure. Existing slot ownership must exclude GPU reads.
        for (int offset=0;offset<BYTES;offset++) persistentDestination.put(destinationOffset+offset,(byte)0);
        persistentDestination.putInt(destinationOffset,width);
        persistentDestination.putInt(destinationOffset+4,height);
        persistentDestination.putInt(destinationOffset+8,(width+3)/4);
        persistentDestination.putInt(destinationOffset+12,(height+3)/4);
        writeMatrix(persistentDestination,destinationOffset+16,inverse);
        // VoxelShadow worldFromView is a padded float4x4. Preserve its upper3x3 column-major;
        // Metal float3x3 has the same16-byte column stride. Receiver guides use this world space.
        for (int column=0;column<3;column++) for (int row=0;row<3;row++) {
            persistentDestination.putFloat(destinationOffset+80+column*16+row*4,
                    actualVoxelParams.getFloat(voxelMatrixOffset+column*16+row*4));
        }
        persistentDestination.putLong(destinationOffset+128,capturedSourceEpoch);
        persistentDestination.putLong(destinationOffset+136,capturedSourceEpoch);
        persistentDestination.putInt(destinationOffset+144,qualified?1:0);
        return true;
    }
    private static boolean range(ByteBuffer bytes,int offset,int length) {
        return bytes!=null && bytes.isDirect() && bytes.order()==ByteOrder.nativeOrder() && offset>=0
                && offset<=bytes.limit() && length<=bytes.limit()-offset;
    }
    private static boolean overlaps(ByteBuffer first,int firstOffset,int firstBytes,
                                    ByteBuffer second,int secondOffset,int secondBytes) {
        // ofBuffer begins at position; indexed absolute get/put offsets begin at index0.
        long firstStart=MemorySegment.ofBuffer(first).address()-first.position()+firstOffset;
        long secondStart=MemorySegment.ofBuffer(second).address()-second.position()+secondOffset;
        return firstStart<secondStart+secondBytes && secondStart<firstStart+firstBytes;
    }
    private static void readMatrix(Matrix4f m,ByteBuffer b,int at) {
        m.zero();
        m.m00(b.getFloat(at)); m.m01(b.getFloat(at+4)); m.m02(b.getFloat(at+8)); m.m03(b.getFloat(at+12));
        m.m10(b.getFloat(at+16)); m.m11(b.getFloat(at+20)); m.m12(b.getFloat(at+24)); m.m13(b.getFloat(at+28));
        m.m20(b.getFloat(at+32)); m.m21(b.getFloat(at+36)); m.m22(b.getFloat(at+40)); m.m23(b.getFloat(at+44));
        m.m30(b.getFloat(at+48)); m.m31(b.getFloat(at+52)); m.m32(b.getFloat(at+56)); m.m33(b.getFloat(at+60));
    }
    private static void writeMatrix(ByteBuffer b,int at,Matrix4f m) {
        b.putFloat(at,m.m00()); b.putFloat(at+4,m.m01()); b.putFloat(at+8,m.m02()); b.putFloat(at+12,m.m03());
        b.putFloat(at+16,m.m10()); b.putFloat(at+20,m.m11()); b.putFloat(at+24,m.m12()); b.putFloat(at+28,m.m13());
        b.putFloat(at+32,m.m20()); b.putFloat(at+36,m.m21()); b.putFloat(at+40,m.m22()); b.putFloat(at+44,m.m23());
        b.putFloat(at+48,m.m30()); b.putFloat(at+52,m.m31()); b.putFloat(at+56,m.m32()); b.putFloat(at+60,m.m33());
    }
}
