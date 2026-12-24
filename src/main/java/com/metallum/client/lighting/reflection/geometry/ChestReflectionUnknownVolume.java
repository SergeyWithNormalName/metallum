package com.metallum.client.lighting.reflection.geometry;

/** Non-radiant uncertainty volume from the official single-axis ChestModel pose sweep.
 * The existing36-float record carries lo,hi,lo; flags distinguish it from visible triangles. */
public final class ChestReflectionUnknownVolume {
    public static final int FLAG = 32;
    private static final double MARGIN = .001; // Outward float emission/fit tolerance, not an invented model extent.
    private ChestReflectionUnknownVolume() { }
    public static float[] sweep(float[][] zero,float[][] half,float[][] full) {
        if(zero==null||half==null||full==null||zero.length==0||zero.length!=half.length||zero.length!=full.length
                ||zero.length>ChestReflectionVertices.MAX_TRIANGLES_PER_OWNER)
            throw new IllegalArgumentException("unprovable chest sweep topology");
        for(int t=0;t<zero.length;t++)if(zero[t]==null||half[t]==null||full[t]==null
                ||zero[t].length!=36||half[t].length!=36||full[t].length!=36)
            throw new IllegalArgumentException("invalid chest sweep record");
        double[] lo={Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY,Double.POSITIVE_INFINITY};
        double[] hi={-Double.MAX_VALUE,-Double.MAX_VALUE,-Double.MAX_VALUE};
        double root2=Math.sqrt(2.0);
        for(int t=0;t<zero.length;t++)for(int vertex=0;vertex<3;vertex++)for(int axis=0;axis<3;axis++) {
            int at=vertex*4+axis;
            double p0=zero[t][at],pm=half[t][at],p1=full[t][at];
            if(!Double.isFinite(p0)||!Double.isFinite(pm)||!Double.isFinite(p1))
                throw new IllegalArgumentException("nonfinite chest pose");
            // f(theta)=c+a*cos(theta)+b*sin(theta), including constant base vertices.
            double c=(p0+p1-root2*pm)/(2.0-root2),a=p0-c,b=p1-c;
            double minimum=Math.min(p0,p1),maximum=Math.max(p0,p1);
            double angle=Math.atan2(b,a);
            for(int turn=-1;turn<=1;turn++) {
                double theta=angle+turn*Math.PI;
                if(theta>=0&&theta<=Math.PI*.5) {
                    double value=c+a*Math.cos(theta)+b*Math.sin(theta);
                    minimum=Math.min(minimum,value);maximum=Math.max(maximum,value);
                }
            }
            lo[axis]=Math.min(lo[axis],minimum);hi[axis]=Math.max(hi[axis],maximum);
        }
        float[] record=new float[36];
        for(int axis=0;axis<3;axis++) {
            record[axis]=(float)(lo[axis]-MARGIN);record[4+axis]=(float)(hi[axis]+MARGIN);
            record[8+axis]=record[axis];
            if(record[axis]<-2||record[4+axis]>18||record[axis]>=record[4+axis])
                throw new IllegalArgumentException("unprovable local chest envelope");
        }
        record[27]=FLAG;record[31]=FLAG;record[35]=FLAG;
        return record;
    }
    /** Independent CPU reference for regression; no render-loop calls. */
    static double entry(float[] record,double[] origin,double[] direction,double limit) {
        double near=0,far=limit;
        for(int axis=0;axis<3;axis++) {
            if(Math.abs(direction[axis])<1e-8) {
                if(origin[axis]<record[axis]||origin[axis]>record[4+axis])return Double.POSITIVE_INFINITY;
            } else {
                double a=(record[axis]-origin[axis])/direction[axis],b=(record[4+axis]-origin[axis])/direction[axis];
                near=Math.max(near,Math.min(a,b));far=Math.min(far,Math.max(a,b));
            }
        }
        return far>=near?near:Double.POSITIVE_INFINITY;
    }
}
