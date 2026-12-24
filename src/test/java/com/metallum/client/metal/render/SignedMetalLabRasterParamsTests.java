package com.metallum.client.metal.render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Prepared CPU/ABI fixture. Root owns compilation/JVM execution; no GPU convention is certified. */
public final class SignedMetalLabRasterParamsTests {
    public static void main(String[] args) {
        var adapter=new SignedMetalLabRasterParams();
        ByteBuffer projection=bytes(64),rotation=bytes(64),packet=bytes(192);
        // Independent projective oracle: view(1,.25,-8,1) -> clip(1,1.25,7.9,8).
        // Off-axis terms exercise jitter/postprojection rather than a scalar depth inverse.
        float[] p={2,0,0,0, 0,3,0,0, .125f,-.0625f,-1,-1, 0,0,-.1f,0};
        for(int i=0;i<16;i++) projection.putFloat(i*4,p[i]);
        float[] world={0,0,-1,0, 0,1,0,0, 1,0,0,0, 0,0,0,1};
        for(int i=0;i<16;i++) rotation.putFloat(i*4,world[i]);
        for(var mapping:SignedMetalLabRasterParams.EmittedClipMapping.values()) {
            check(adapter.write(projection,0,rotation,0,mapping,packet,16,256,128,73,true),"projective packet");
            double[] clip={1,mapping.flipY?-1.25:1.25,mapping.remapDepth?(7.9+8)*.5:7.9,8};
            double[] recovered=new double[4];
            for(int row=0;row<4;row++) for(int column=0;column<4;column++)
                recovered[row]+=packet.getFloat(32+column*16+row*4)*clip[column];
            for(int i=0;i<3;i++) recovered[i]/=recovered[3];
            near(recovered[0],1); near(recovered[1],.25); near(recovered[2],-8);
            check(packet.getInt(16)==256 && packet.getInt(20)==128 && packet.getInt(24)==64 && packet.getInt(28)==32,"extents");
            check(packet.getLong(144)==73 && packet.getLong(152)==73 && packet.getInt(160)==1,"epoch and qualification offsets");
            check(packet.getFloat(104)==-1 && packet.getFloat(108)==0
                    && packet.getFloat(116)==1 && packet.getFloat(128)==1,"padded world rotation columns");
        }
        packet.putLong(0,0x123456789ABCDEFL);
        check(!adapter.write(projection,0,rotation,0,null,packet,16,256,128,73,true),"missing emitted convention refuses");
        check(packet.getLong(0)==0x123456789ABCDEFL,"failed packet remains untouched");
        projection.putFloat(0,Float.NaN);
        check(!adapter.write(projection,0,rotation,0,SignedMetalLabRasterParams.EmittedClipMapping.METAL_DEPTH_UNCHANGED_Y_UNCHANGED,
                packet,16,256,128,73,true),"nonfinite projection refuses");
        projection.putFloat(0,2);
        check(!adapter.write(projection,0,rotation,0,SignedMetalLabRasterParams.EmittedClipMapping.METAL_DEPTH_UNCHANGED_Y_UNCHANGED,
                projection,0,256,128,73,true),"destination bounds/alias refusal");
        ByteBuffer shared=bytes(256);
        for(int i=0;i<16;i++) shared.putFloat(i*4,p[i]);
        check(!adapter.write(shared,0,rotation,0,SignedMetalLabRasterParams.EmittedClipMapping.METAL_DEPTH_UNCHANGED_Y_UNCHANGED,
                shared,16,256,128,73,true),"native source/destination ranges overlap");
        check(shared.getFloat(0)==2 && shared.getFloat(32)==.125f,"alias refusal preserves actual producer uniforms");
        check(!adapter.write(projection,0,rotation,0,SignedMetalLabRasterParams.EmittedClipMapping.METAL_DEPTH_UNCHANGED_Y_UNCHANGED,
                packet,16,256,128,0,true),"unidentified source refuses");
        System.out.println("SIGNED_METAL_LAB_RASTER_PARAMS PASS; emitted GPU convention remains unqualified");
    }
    private static ByteBuffer bytes(int n){return ByteBuffer.allocateDirect(n).order(ByteOrder.nativeOrder());}
    private static void near(double actual,double expected){check(Math.abs(actual-expected)<1.0e-4,"projective inverse "+actual+" != "+expected);}
    private static void check(boolean condition,String name){if(!condition)throw new AssertionError(name);}
}
