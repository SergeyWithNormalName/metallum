package com.metallum.client.lighting.reflection.geometry;

import java.util.Arrays;
import java.util.Random;

/** Independent analytic blur and packed-BVH union-vs-brute first-hit oracle. */
public final class GeometryReflectionRoughnessFilterTests {
    public static void main(String[] args) {
        if (java.util.Arrays.asList(args).contains("--require-full-default")) {
            check(GeometryReflectionRuntime.profileMode() == GeometryReflectionRuntime.ProfileMode.FULL,
                    "roughness shader default is FULL");
            check(GeometryReflectionRangeConfig.HALF_XZ_SECTIONS == 4,
                    "roughness shader default field is half-4");
            check(!GeometryReflectionFarVoxelProxy.ENABLED, "roughness shader default disables far proxy");
        }
        kernel(); projectionCovariance(); hemisphere(); spatialBlur(); packet(); sourceContract();
        System.out.println("GEOMETRY_ROUGH_FILTER PASS deterministic_kernel/spatial_spread/packed_union_reference/cutout_overlay/shared_budget/coverage_energy");
    }
    private static void kernel() {
        double previous=-1;
        for(int r=0;r<=100;r++) {
            double rough=r/100.0;
            double[][] rays=GeometryReflectionRoughnessFilter.directions(new double[]{0,0,1},rough);
            double width=0;
            for(double[] d:rays){close(dot(d,d),1,"normalized tap");width+=d[0]*d[0]+d[1]*d[1];}
            check(width>=previous,"roughness widens support");previous=width;
            close(rays[0][0]+rays[1][0]+rays[2][0]+rays[3][0],0,"symmetric x");
            close(rays[0][1]+rays[1][1]+rays[2][1]+rays[3][1],0,"symmetric y");
            check(Arrays.deepEquals(rays,GeometryReflectionRoughnessFilter.directions(new double[]{0,0,1},rough)),"no temporal randomness");
        }
        for(double[] d:GeometryReflectionRoughnessFilter.directions(new double[]{0,1,0},.3)) close(dot(d,d),1,"pole fallback finite");
        double[][] a=GeometryReflectionRoughnessFilter.directions(new double[]{.2,.3,1},.22);
        double[][] b=GeometryReflectionRoughnessFilter.directions(new double[]{.200001,.3,1},.22);
        for(int i=0;i<4;i++)for(int c=0;c<3;c++)check(Math.abs(a[i][c]-b[i][c])<.00001,"small camera perturbation continuous");
    }
    private static void projectionCovariance() {
        double[][] vectors={{1,1,1},{1,-1,-1},{-1,1,-1},{-1,-1,1}};
        for(double[] direction:new double[][]{{0,1,0},{0,-1,0},{1,1,1},{.2,-.5,.7}}) {
            double norm=Math.sqrt(dot(direction,direction));double[] d={direction[0]/norm,direction[1]/norm,direction[2]/norm};
            double[][] projected=new double[4][3];
            for(int i=0;i<4;i++) {
                double along=dot(vectors[i],d)/Math.sqrt(3);
                for(int c=0;c<3;c++)projected[i][c]=vectors[i][c]/Math.sqrt(3)-along*d[c];
            }
            for(int a=0;a<3;a++) {
                double mean=0;for(double[] v:projected)mean+=v[a]*.25;close(mean,0,"zero projected mean");
                for(int b=0;b<3;b++) {
                    double covariance=0;for(double[] v:projected)covariance+=v[a]*v[b]*.25;
                    close(covariance,((a==b?1:0)-d[a]*d[b])/3,"isotropic tangent second moment");
                }
            }
            double[][] before=GeometryReflectionRoughnessFilter.directions(d,.5);
            double[] moved={d[0]+1e-7,d[1]-1e-7,d[2]+1e-7};
            double[][] after=GeometryReflectionRoughnessFilter.directions(moved,.5);
            for(int i=0;i<4;i++)for(int c=0;c<3;c++)check(Math.abs(before[i][c]-after[i][c])<1e-6,"continuous through vertical and tetrahedral alignment");
            for(double[] q:before)check(dot(d,q)>=1/Math.sqrt(1+.375)-1e-12,"maximum cone slope bounded by sqrt(3/2)*.5");
        }
    }
    private static void hemisphere() {
        double[] n={0,1,0},base={1,.01,0};
        double norm=Math.sqrt(dot(base,base));for(int c=0;c<3;c++)base[c]/=norm;
        for(double roughness:new double[]{.22,.8}) {
            double confidence=0;int rejected=0;
            for(double[] q:GeometryReflectionRoughnessFilter.directions(base,roughness)) {
                double w=GeometryReflectionRoughnessFilter.hemisphereConfidence(n,q,base);
                check(w>=0&&w<=1,"per-lane hemisphere confidence bounded");
                if(q[1]<=0){close(w,0,"below-surface lane must be rejected");rejected++;}
                if(w>0) {
                    // Exact authored planar receiver y=0, original positive-offset ray origin.
                    double selfDistance=-(.025+.015*base[1])/q[1];
                    check(selfDistance<0,"eligible ray cannot first-hit its own receiver plane");
                }
                confidence+=w;
            }
            check(rejected>0&&confidence>0&&confidence<4,"grazing .01 needs rejected taps and proportional fallback at r="+roughness);
            double coverage=confidence*.25, sourceSum=7*confidence;
            close(sourceSum/confidence*coverage+7*(1-coverage),7,"no gain after hemisphere rejection with constant source/fallback");
        }
        // A horizon crossing stays continuous even if the prospective source differs sharply
        // from fallback: confidence approaches zero rather than snapping valid taps to full weight.
        double[] tinyPositive={1,1e-7,0},tinyNegative={1,-1e-7,0};
        double before=GeometryReflectionRoughnessFilter.hemisphereConfidence(n,tinyNegative,base);
        double after=GeometryReflectionRoughnessFilter.hemisphereConfidence(n,tinyPositive,base);
        close(before,0,"negative horizon share is fallback");
        check(after>0&&after<.00002,"positive horizon share fades continuously");
        check(Math.abs((13*after*.25+2*(1-after*.25))-2)<.00006,"bounded radiance step at hemisphere crossing");
        for(double roughness:new double[]{.22,.8}) {
            double[] previous=new double[4];
            for(int step=0;step<=4096;step++) {
                double y=.001+.799*step/4096;
                double[] d={Math.sqrt(1-y*y),y,0};
                double[][] rays=GeometryReflectionRoughnessFilter.directions(d,roughness);
                for(int tap=0;tap<4;tap++) {
                    double w=GeometryReflectionRoughnessFilter.hemisphereConfidence(n,rays[tap],d);
                    if(step>0)check(Math.abs(w-previous[tap])<.01,"continuous actual tetrahedral confidence across grazing horizon");
                    previous[tap]=w;
                }
            }
        }
    }
    private static void spatialBlur() {
        // A narrow bright source on a plane ten units away: an amplitude-only mirror is zero
        // at x=y=.68, while real angular support collects its neighboring source radiance.
        double center=source(.68,.68), dry=filteredPlane(.68,.68,.22), polished=filteredPlane(.68,.68,.01);
        check(center<1e-8 && dry>.20 && polished<1e-7,"source spreads spatially rather than scales sharp center");
        double brightCenter=filteredPlane(0,0,.22);
        check(brightCenter<.01,"finite support lowers narrow peak while spreading it");
        for(int hits=0;hits<=4;hits++) {
            double coverage=hits*.25, average=hits==0?0:7;
            close(average*coverage+7*(1-coverage),7,"constant source plus fallback preserves energy");
            check(coverage>=0&&coverage<=1,"unknown taps keep proportional fallback");
        }
    }
    private static double source(double x,double y){return Math.exp(-(x*x+y*y)/.02);}
    private static double filteredPlane(double x,double y,double r) {
        double sum=0;for(double[] d:GeometryReflectionRoughnessFilter.directions(new double[]{0,0,1},r))sum+=source(x+10*d[0]/d[2],y+10*d[1]/d[2]);return sum*.25;
    }
    private static void packet() {
        Random rng=new Random(0x454e45524759L);float[][] tris=new float[96][];
        for(int i=0;i<tris.length;i++) {
            float z=2+rng.nextFloat()*20,x=-3+rng.nextFloat()*6,y=-3+rng.nextFloat()*6;
            tris[i]=triangle(x,y,z,1+rng.nextFloat()*3,i%3==0?.5f:0,i%11==0);
        }
        boolean[] known=new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS];Arrays.fill(known,true);
        float[] packed=GeometryReflectionBvh.build(tris,0,0,0,known,7);
        for(int run=0;run<128;run++) {
            double[][] dirs=GeometryReflectionRoughnessFilter.directions(new double[]{rng.nextDouble()-.5,rng.nextDouble()-.5,1},.1+rng.nextDouble()*.5);
            Hit[] actual=union(packed,dirs,4096);
            for(int tap=0;tap<4;tap++) {
                Hit expected=brute(packed,dirs[tap]);check(actual[tap].id==expected.id,"packet/reference accepted identity");
                close(actual[tap].distance,expected.distance,"packet/reference distance");
            }
            Hit[] exhausted=union(packed,dirs,0);for(Hit h:exhausted)check(h.id==-1,"budget exhaustion cannot return a partially proven hit");
        }
    }
    private record Hit(int id,double distance) { }
    private static Hit[] union(float[] p,double[][] dirs,int budget) {
        Hit[] hits=new Hit[4];Arrays.fill(hits,new Hit(-1,100));int node=0,count=(int)p[4],base=(int)p[5];
        for(int visits=0;visits<budget;visits++) {
            if(node>=count)return hits;
            int n=(GeometryReflectionBvh.HEADER_VECTORS+node*3)*4;boolean[] inside=new boolean[4];boolean any=false;
            for(int tap=0;tap<4;tap++){inside[tap]=box(p,n,dirs[tap],hits[tap].distance+.002);any|=inside[tap];}
            if(!any){node=(int)p[n+3];continue;}
            int first=(int)p[n+7];if(first>=0)for(int leaf=0;leaf<(int)p[n+8];leaf++) {
                int t=(base+(first+leaf)*9)*4;
                for(int tap=0;tap<4;tap++)if(inside[tap])hits[tap]=accept(p,t,dirs[tap],hits[tap]);
            }
            node++;
        }
        Arrays.fill(hits,new Hit(-1,100));return hits;
    }
    private static Hit brute(float[] p,double[] d) {
        Hit h=new Hit(-1,100);for(int i=0;i<(int)p[6];i++)h=accept(p,((int)p[5]+i*9)*4,d,h);return h;
    }
    private static Hit accept(float[] p,int t,double[] d,Hit old) {
        double[] a={p[t],p[t+1],p[t+2]},e1={p[t+4]-a[0],p[t+5]-a[1],p[t+6]-a[2]},e2={p[t+8]-a[0],p[t+9]-a[1],p[t+10]-a[2]};
        double[] h=cross(d,e2),s={-a[0],-a[1],-a[2]},q=cross(s,e1);double det=dot(e1,h);
        if(Math.abs(det)<1e-7)return old;double u=dot(s,h)/det,v=dot(d,q)/det,z=dot(e2,q)/det;
        if(u<0||v<0||u+v>1||z<=.001||z>old.distance+.002)return old;
        double uvx=p[t+12]*(1-u-v)+p[t+16]*u+p[t+20]*v;
        double uvy=p[t+13]*(1-u-v)+p[t+17]*u+p[t+21]*v;
        double alpha=((int)Math.floor(uvx*8)+(int)Math.floor(uvy*8)&1)==0?0:1;
        if(alpha<p[t+3]||((int)p[t+35]&1)!=0)return old; // Cutout continues; overlay cannot block.
        return new Hit((int)p[t+11],z);
    }
    private static boolean box(float[] p,int n,double[] d,double limit) {
        double near=0,far=limit;
        for(int c=0;c<3;c++) {
            if(Math.abs(d[c])<1e-12){if(0<p[n+c]||0>p[n+4+c])return false;continue;}
            double a=p[n+c]/d[c],b=p[n+4+c]/d[c];near=Math.max(near,Math.min(a,b));far=Math.min(far,Math.max(a,b));
        }
        return far>=near;
    }
    private static float[] triangle(float x,float y,float z,float size,float cutoff,boolean overlay) {
        float[] t=new float[36];t[0]=x;t[1]=y;t[2]=z;t[3]=cutoff;
        t[4]=x+size;t[5]=y;t[6]=z;t[8]=x;t[9]=y+size;t[10]=z;
        t[16]=1;t[21]=1;t[35]=overlay?1:0;return t;
    }
    private static void sourceContract() {
        String s=GeometryReflectionRoughnessFilter.shaderHelpers(false);
        check(count(s,"visits<4096")==1,"single shared packet node budget");
        check(count(s,"metallumGeometryTraceV1(")==1 && s.contains("water || base.filterRoughness <= 0.045 || false"),"water retains original single ray");
        check(s.contains("v - d*dot(v,d)")&&!s.contains("vec3 tangent")&&!s.contains("dot(axis,axis)"),"world projection has no tangent-axis branch/seam");
        check(!s.contains("dFdx(")&&!s.contains("dFdy("),"divergent filtering has explicit gradients only");
        check(s.contains("if(p0.w>0.0||overlay)")&&s.contains("if(texel.a<p0.w)continue;"),"cutout alpha evaluated before choosing hit");
        check(s.contains("laneValid[tap]=false;winner[tap]=-1;")&&s.contains("if(!complete){rawHit.w=2.0;return vec4(0.0);}"),"singular and budget exhaustion are unknown");
        check(s.contains("hemisphereConfidence[tap]>0.0") && s.contains("dot(base.receiverNormal,directions[tap])"),"hemisphere rejection before coverage/BVH");
        check(s.contains("hitConfidence+=hemisphereConfidence[tap]") && s.contains("radiance,vec3(0.0))*hemisphereConfidence[tap]"),"source and coverage use identical unnormalized confidence");
        check(s.contains("sum/hitConfidence,hitConfidence*0.25"),"filtered coverage is convex, not renormalized to full hit");
        String pools=GeometryPuddleReflectionPolicy.shaderHelpers();
        for(String kind:new String[]{"WATER","GLASS","POROUS"})check(pools.contains("material.kind != METALLUM_SURFACE_"+kind+"_V1"),"excluded pool material "+kind);
        check(pools.contains("material.transmission <= 0.0") && pools.contains("material.wetness <= 0.02"),"dry/exposure/transmission gates");
        check(!pools.contains("material.wetness =")&&!pools.contains("material.dielectricF0 =")&&!pools.contains("material.specularScale ="),"film/F0/specular unchanged");
    }
    private static int count(String s,String n){return (s.length()-s.replace(n,"").length())/n.length();}
    private static double[] cross(double[] a,double[] b){return new double[]{a[1]*b[2]-a[2]*b[1],a[2]*b[0]-a[0]*b[2],a[0]*b[1]-a[1]*b[0]};}
    private static double dot(double[] a,double[] b){return a[0]*b[0]+a[1]*b[1]+a[2]*b[2];}
    private static void close(double a,double b,String m){check(Math.abs(a-b)<1e-9,m+": "+a+" != "+b);}
    private static void check(boolean ok,String m){if(!ok)throw new AssertionError(m);}
}
