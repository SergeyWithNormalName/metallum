package com.metallum.client.lighting.reflection.geometry;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.List;

/** Reused render-thread sink for actual Model.renderToBuffer vertices after sprite.wrap().
 * Output is section-local, the same36-float material record as terrain. No guessed cubes. */
public final class ChestReflectionVertices implements VertexConsumer {
    public static final int MAX_TRIANGLES_PER_OWNER = 256;
    private final float[][] quad = new float[4][13];
    private final List<float[]> result = new ArrayList<>();
    private int count;
    private boolean failed, envelopeEmission;
    public void reset() { count=0; failed=false; envelopeEmission=false; result.clear(); }
    void resetEnvelopeEmission() { reset();envelopeEmission=true; }
    private float[] current() { if (count==0) throw new IllegalStateException("no chest vertex"); return quad[(count-1)&3]; }
    @Override public VertexConsumer addVertex(float x,float y,float z) {
        if ((count&3)==0 && count>0) finishQuad();
        float[] v=quad[count&3]; java.util.Arrays.fill(v,0); v[0]=x;v[1]=y;v[2]=z;count++;return this;
    }
    @Override public VertexConsumer setColor(int red,int green,int blue,int alpha) {
        return setColor((alpha&255)<<24 | (red&255)<<16 | (green&255)<<8 | (blue&255));
    }
    @Override public VertexConsumer setColor(int argb) {
        float[] v=current();v[5]=linear(((argb>>16)&255)/255f);v[6]=linear(((argb>>8)&255)/255f);v[7]=linear((argb&255)/255f);
        if ((argb>>>24)!=255) failed=true;return this;
    }
    @Override public VertexConsumer setUv(float u,float v) { current()[3]=u;current()[4]=v;return this; }
    @Override public VertexConsumer setUv1(int u,int v) { return this; }
    @Override public VertexConsumer setUv2(int block,int sky) { current()[8]=block/256f;current()[9]=sky/256f;return this; }
    @Override public VertexConsumer setNormal(float x,float y,float z) { current()[10]=x;current()[11]=y;current()[12]=z;return this; }
    @Override public VertexConsumer setLineWidth(float width) { return this; }
    private static float linear(float c) { return c<=.04045f ? c/12.92f : (float)Math.pow((c+.055f)/1.055f,2.4); }
    private void finishQuad() {
        if(result.size()+2>MAX_TRIANGLES_PER_OWNER){failed=true;return;}
        triangle(0,1,2); triangle(2,3,0);
    }
    private void triangle(int a,int b,int c) {
        float[] va=quad[a],vb=quad[b],vc=quad[c];
        double ax=vb[0]-va[0],ay=vb[1]-va[1],az=vb[2]-va[2];
        double bx=vc[0]-va[0],by=vc[1]-va[1],bz=vc[2]-va[2];
        double nx=ay*bz-az*by,ny=az*bx-ax*bz,nz=ax*by-ay*bx;
        // Official entityCutoutCull uses outward CCW emission. A changed/model-modified
        // winding is unsupported rather than silently admitting a back face.
        if(nx*va[10]+ny*va[11]+nz*va[12]<=1e-10)failed=true;
        float[] t=new float[36]; int[] indices={a,b,c};
        for(int i=0;i<3;i++) {
            float[] v=quad[indices[i]];
            // This subtree belongs to one section. Crossing it needs an explicit owner recipe.
            for(int j=0;j<3;j++)if(v[j]<(envelopeEmission?-2f:-1e-5f)||v[j]>(envelopeEmission?18f:16f+1e-5f))failed=true;
            if(v[3]<0f||v[3]>1f||v[4]<0f||v[4]>1f)failed=true;
            for(int j=0;j<3;j++)t[i*4+j]=v[j];
            t[12+i*4]=v[3];t[13+i*4]=v[4];t[14+i*4]=v[8];t[15+i*4]=v[9];
            t[24+i*4]=v[5];t[25+i*4]=v[6];t[26+i*4]=v[7];
            t[27+i*4]=ChestReflectionBindingAbi.ATLAS_FLAG | ChestReflectionBindingAbi.CULL_FLAG;
        }
        t[3]=.1f; // Verified ENTITY_CUTOUT_CULL alpha threshold; no emission/overlay.
        for(float v:t)if(!Float.isFinite(v))failed=true;
        result.add(t);
    }
    public float[][] finish() {
        if(count>0){if((count&3)!=0)failed=true;else finishQuad();}
        if(failed||result.isEmpty())throw new IllegalArgumentException("invalid/oversized chest emission");
        count=0;return result.toArray(float[][]::new);
    }
}
