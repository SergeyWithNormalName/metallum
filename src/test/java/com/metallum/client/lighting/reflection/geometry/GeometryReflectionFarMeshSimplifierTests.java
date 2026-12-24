package com.metallum.client.lighting.reflection.geometry;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

/** Focused CPU check of accepted compact-quad sidecars and near/far output. */
public final class GeometryReflectionFarMeshSimplifierTests {
    private GeometryReflectionFarMeshSimplifierTests() {}
    public static void main(String[] args) {
        Object receipt = new Object();
        long atlasEpoch = 7;
        int ax = (int)GeometryReflectionRangeConfig.ANCHOR_X, ay = (int)GeometryReflectionRangeConfig.ANCHOR_Y,
                az = (int)GeometryReflectionRangeConfig.ANCHOR_Z;
        float[][] near = wall(new int[][] {{ax, ay, az}, {ax, ay + 2, az}, {ax, ay + 2, az + 2}, {ax, ay, az + 2}});
        var nearResult = GeometryReflectionFarMeshSimplifier.simplify(receipt, atlasEpoch, near,
                new GeometryReflectionMesh.QuadSource[] {new GeometryReflectionMesh.QuadSource(true, 0)}, 0, 0, 0);
        check(nearResult.outputTriangles() == 2, "near keeps exact primitive count");
        check(same(near[0], nearResult.triangles()[0]), "near source appearance remains exact");
        check(!hasFlag(nearResult.triangles()[0], 64) && !hasFlag(nearResult.triangles()[0], 128), "near has detailed tier");

        float[][] transitionInput = wall(new int[][] {{ax + 54, ay, az}, {ax + 54, ay + 2, az}, {ax + 54, ay + 2, az + 2}, {ax + 54, ay, az + 2}});
        var transition = GeometryReflectionFarMeshSimplifier.simplify(receipt, atlasEpoch, transitionInput,
                new GeometryReflectionMesh.QuadSource[] {new GeometryReflectionMesh.QuadSource(true, 0)}, 0, 0, 0);
        check(transition.coarsenedQuads() == 1 && hasFlag(transition.triangles()[0], 128), "intermediate distance uses smooth appearance transition");
        check(!hasFlag(transition.triangles()[0], 64), "transition keeps the filtered source sampler");

        float[][] far = concat(wall(new int[][] {{ax + 128, ay - 10, az - 2}, {ax + 128, ay - 8, az - 2}, {ax + 128, ay - 8, az}, {ax + 128, ay - 10, az}}),
                wall(new int[][] {{ax + 128, ay - 10, az}, {ax + 128, ay - 8, az}, {ax + 128, ay - 8, az + 2}, {ax + 128, ay - 10, az + 2}}));
        int pageX = Math.floorDiv(ax + 128, 16) * 16, pageY = Math.floorDiv(ay - 10, 16) * 16,
                pageZ = Math.floorDiv(az - 2, 16) * 16;
        var farResult = GeometryReflectionFarMeshSimplifier.simplify(receipt, atlasEpoch, far,
                new GeometryReflectionMesh.QuadSource[] {
                        new GeometryReflectionMesh.QuadSource(true, 0), new GeometryReflectionMesh.QuadSource(true, 0)}, pageX, pageY, pageZ);
        check(farResult.coarsenedQuads() == 2, "both eligible far source quads are coarsened");
        check(farResult.mergedQuads() == 1 && farResult.outputTriangles() == 2, "exact adjacent opaque quads merge");
        check(hasFlag(farResult.triangles()[0], 64), "merged far output uses fully coarse shader path");

        var cutout = GeometryReflectionFarMeshSimplifier.simplify(receipt, atlasEpoch, far,
                new GeometryReflectionMesh.QuadSource[] {
                        new GeometryReflectionMesh.QuadSource(false, 0), new GeometryReflectionMesh.QuadSource(false, 0)}, pageX, pageY, pageZ);
        check(cutout.outputTriangles() == 4 && cutout.coarsenedQuads() == 0, "cutout never enters opaque simplifier");

        float[][] holed = concat(wall(new int[][] {{ax + 128, ay - 10, az - 2}, {ax + 128, ay - 8, az - 2}, {ax + 128, ay - 8, az}, {ax + 128, ay - 10, az}}),
                wall(new int[][] {{ax + 128, ay - 10, az + 1}, {ax + 128, ay - 8, az + 1}, {ax + 128, ay - 8, az + 3}, {ax + 128, ay - 10, az + 3}}));
        var holeResult = GeometryReflectionFarMeshSimplifier.simplify(receipt, atlasEpoch, holed,
                new GeometryReflectionMesh.QuadSource[] {
                        new GeometryReflectionMesh.QuadSource(true, 0), new GeometryReflectionMesh.QuadSource(true, 0)}, pageX, pageY, pageZ);
        check(holeResult.outputTriangles() == 4, "one-block source hole is preserved");
        actualCompactVariableShrink(receipt, atlasEpoch);
        farVoxelProxyCases(atlasEpoch);
        System.out.println("GeometryReflectionFarMeshSimplifierTests PASS");
    }

    private static void farVoxelProxyCases(long atlasEpoch) {
        boolean enabled = GeometryReflectionFarVoxelProxy.ENABLED;
        long nonzeroSection = net.minecraft.core.SectionPos.asLong(20, 5, 30);
        Object world = new Object(), owner = new Object(), source = new Object();
        var receipt = new GeometryReflectionScene.Stamp(world, 3L, nonzeroSection, 1L, owner, source, 0L);
        int anchorX=(int)GeometryReflectionRangeConfig.ANCHOR_X;
        int anchorY=(int)GeometryReflectionRangeConfig.ANCHOR_Y;
        int anchorZ=(int)GeometryReflectionRangeConfig.ANCHOR_Z;
        int cellX=anchorX+64, cellY=anchorY, cellZ=anchorZ;
        int baseX=Math.floorDiv(cellX,16)*16, baseY=Math.floorDiv(cellY,16)*16,
                baseZ=Math.floorDiv(cellZ,16)*16; // Nonzero source-section-relative offsets.
        float[][] wall = proxyWallQuads(8, cellX, cellY, cellZ, 0, -1);
        var provenance = proxyTags(8, 0);
        var result = GeometryReflectionFarMeshSimplifier.simplify(receipt, atlasEpoch, wall, provenance,
                baseX,baseY,baseZ,false);
        var stats=result.proxyStats();
        if (enabled) {
            check(stats.sourceQuads()==8 && stats.solidPassQuads()==8 && stats.distanceFarQuads()==8,
                    "far proxy histogram reports source pass and distance census");
            check(stats.proxiedCells()==1 && stats.proxiedSourceTriangles()==16 && stats.proxyTriangles()==12,
                    "distant mixed-face cell is represented by one cheaper 12-triangle box");
            check(result.outputTriangles()==12 && result.outputTriangles()<result.sourceTriangles(),
                    "accepted far source reduction is positive");
            check(hasFlag(result.triangles()[0],GeometryReflectionFarVoxelProxy.PROXY_FLAG),
                    "proxy carries dedicated shader tier flag");
            float minX=Float.POSITIVE_INFINITY,minY=minX,minZ=minX,maxX=Float.NEGATIVE_INFINITY,maxY=maxX,maxZ=maxX;
            for(float[] triangle:result.triangles())for(int c=0;c<3;c++){
                minX=Math.min(minX,triangle[c*4]);maxX=Math.max(maxX,triangle[c*4]);
                minY=Math.min(minY,triangle[c*4+1]);maxY=Math.max(maxY,triangle[c*4+1]);
                minZ=Math.min(minZ,triangle[c*4+2]);maxZ=Math.max(maxZ,triangle[c*4+2]);
            }
            check(minX==cellX&&maxX==cellX+4&&minY==cellY&&maxY==cellY+4&&minZ==cellZ&&maxZ==cellZ+4,
                    "nonzero receipt key and offsets place proxy within the expected 16-block source section");
            // Source has a partial wall in this cell. The coarse closed box deliberately adds
            // other faces/area; this remains a surface approximation, not world occupancy.
            check(minX<cellX+1 || maxZ>cellZ+2, "proxy intentionally thickens the sparse source wall");
        } else {
            check(stats.sourceQuads()==0 && stats.proxiedCells()==0 && result.outputTriangles()==result.sourceTriangles(),
                    "proxy-off control preserves source geometry and triangle count");
            for(float[] triangle:result.triangles()) check(!hasFlag(triangle,GeometryReflectionFarVoxelProxy.PROXY_FLAG),
                    "default-off source has no proxy flags");
        }

        int nearX=anchorX-8, nearY=anchorY-8, nearZ=anchorZ-8;
        float[][] near=proxyWallQuads(1,nearX,nearY,nearZ,0,-1);
        var nearTags=proxyTags(1,0);
        var nearResult=GeometryReflectionFarMeshSimplifier.simplify(receipt,atlasEpoch,near,nearTags,
                Math.floorDiv(nearX,16)*16,Math.floorDiv(nearY,16)*16,Math.floorDiv(nearZ,16)*16,false);
        check(nearResult.outputTriangles()==2 && same(near[0],nearResult.triangles()[0])
                        && same(near[1],nearResult.triangles()[1]),
                "near source triangles stay byte-exact with the proxy switch enabled or disabled");
        check(nearResult.proxyStats().proxiedCells()==0,"near cell cannot become a coarse proxy");

        int guardX=anchorX+60, guardY=anchorY, guardZ=anchorZ;
        float[][] belowGuard=proxyWallQuads(8,guardX,guardY,guardZ,0,-1);
        var guardResult=GeometryReflectionFarMeshSimplifier.simplify(receipt,atlasEpoch,belowGuard,proxyTags(8,0),
                Math.floorDiv(guardX,16)*16,Math.floorDiv(guardY,16)*16,Math.floorDiv(guardZ,16)*16,false);
        check(guardResult.proxyStats().proxiedCells()==0
                        && (!enabled||guardResult.proxyStats().guardRejectedQuads()==8),
                "whole-cell 64-block anchor guard rejects the nearer 4-block cell");

        float[][] unsupported=proxyWallQuads(8,cellX,cellY,cellZ,0,0);
        unsupported[0][27] = (int)unsupported[0][27] | 8; // Entity source marker poisons its whole coarse cell.
        var unsafeResult=GeometryReflectionFarMeshSimplifier.simplify(receipt,atlasEpoch,unsupported,proxyTags(8,0),
                baseX,baseY,baseZ,false);
        check(unsafeResult.proxyStats().proxiedCells()==0 && (!enabled
                        || unsafeResult.proxyStats().entityQuads()==1 && unsafeResult.proxyStats().unsafeFlagQuads()==1),
                "unsupported entity flag prevents a cell proxy");

        for (int flag : new int[]{1,16,32}) {
            float[][] marked=proxyWallQuads(8,cellX,cellY,cellZ,0,-1);
            marked[0][27] = (int)marked[0][27] | flag;
            var markedResult=GeometryReflectionFarMeshSimplifier.simplify(receipt,atlasEpoch,marked,proxyTags(8,0),
                    baseX,baseY,baseZ,false);
            check(markedResult.proxyStats().proxiedCells()==0 && (!enabled||markedResult.proxyStats().unsafeFlagQuads()==1),
                    "overlay/chest/UNKNOWN source flags veto their coarse cell");
        }

        float[][] cutout=proxyWallQuads(8,cellX,cellY,cellZ,2,-1);
        var cutoutResult=GeometryReflectionFarMeshSimplifier.simplify(receipt,atlasEpoch,cutout,proxyTags(8,2),
                baseX,baseY,baseZ,false);
        check(cutoutResult.proxyStats().proxiedCells()==0
                        && (!enabled||cutoutResult.proxyStats().cutoutQuads()==8),
                "cutout source remains exact in the initial proxy implementation");

        float[][] straddling=proxyWallQuads(9,cellX,cellY,cellZ,0,-1);
        for(int t=16;t<18;t++)for(int c=0;c<3;c++){
            int i=c*4+1;
            if(straddling[t][i]==cellY+4)straddling[t][i]=cellY+3;
        }
        var straddlingResult=GeometryReflectionFarMeshSimplifier.simplify(receipt,atlasEpoch,straddling,
                proxyTags(9,0),baseX,baseY,baseZ,false);
        check(straddlingResult.proxyStats().proxiedCells()==0,
                "a source quad straddling a 4-block cell boundary vetoes every touched cell");

        var externalResult=GeometryReflectionFarMeshSimplifier.simplify(receipt,atlasEpoch,wall,provenance,
                baseX,baseY,baseZ,true);
        check(externalResult.proxyStats().proxiedCells()==0 && externalResult.outputTriangles()==16,
                "separate chest/entity section geometry disables terrain proxies for that section");

        int[] materials=new int[8]; materials[7]=8;
        float[][] materialMix=proxyWallQuads(8,cellX,cellY,cellZ,0,-1);
        for(int c=0;c<2;c++) materialMix[14+c][7]=1f;
        var materialResult=GeometryReflectionFarMeshSimplifier.simplify(receipt,atlasEpoch,materialMix,
                proxyTags(8,materials),baseX,baseY,baseZ,false);
        check(materialResult.proxyStats().proxiedCells()==0,"mixed compact materials never share a closed proxy cell");

        float[][] spriteMix=proxyWallQuads(8,cellX,cellY,cellZ,0,-1);
        for(int c=0;c<3;c++){
            int i=14+c;
            float original=spriteMix[14][12+c*4];
            spriteMix[14][12+c*4]=.1f+.8f*original;
            spriteMix[15][12+c*4]=.1f+.8f*spriteMix[15][12+c*4];
        }
        var spriteResult=GeometryReflectionFarMeshSimplifier.simplify(receipt,atlasEpoch,spriteMix,proxyTags(8,0),
                baseX,baseY,baseZ,false);
        check(spriteResult.proxyStats().proxiedCells()==0
                        && (!enabled||spriteResult.proxyStats().cellCompatibilityVetoQuads()>0),
                "different atlas sprite UV bounds never share a proxy appearance sample");
    }

    private static GeometryReflectionMesh.QuadSource[] proxyTags(int count,int material) {
        int[] materials=new int[count]; java.util.Arrays.fill(materials,material);
        return proxyTags(count,materials);
    }
    private static GeometryReflectionMesh.QuadSource[] proxyTags(int count,int[] materials) {
        GeometryReflectionMesh.QuadSource[] tags=new GeometryReflectionMesh.QuadSource[count];
        for(int i=0;i<count;i++) tags[i]=new GeometryReflectionMesh.QuadSource(true,materials[i]);
        return tags;
    }
    private static float[][] proxyWallQuads(int count,int x,int y,int z,int material,int unsafeQuad) {
        float[][] output=new float[count*2][];
        for(int q=0;q<count;q++) {
            int row=q/2,col=q%2;
            float[][] points={{x+1,y+row,z+col},{x+1,y+row+1,z+col},
                    {x+1,y+row+1,z+col+1},{x+1,y+row,z+col+1}};
            int[][] indices={{0,1,2},{2,3,0}};
            for(int t=0;t<2;t++) {
                float[] tri=new float[36];
                for(int c=0;c<3;c++) {
                    int v=indices[t][c];
                    for(int axis=0;axis<3;axis++) tri[c*4+axis]=points[v][axis];
                    tri[12+c*4]=v==0||v==3?0:1;
                    tri[13+c*4]=v<2?0:1;
                    tri[14+c*4]=tri[15+c*4]=.75f;
                    float tint=.1f+q*.07f;
                    tri[24+c*4]=tint;tri[25+c*4]=.6f;tri[26+c*4]=.4f;
                    if(q==unsafeQuad&&t==0&&c==0)tri[27+c*4]=8;
                }
                tri[3]=((material>>>1)&3)==0?0:.1f;
                tri[7]=((material>>>3)&15)/15f;
                output[q*2+t]=tri;
            }
        }
        return output;
    }

    private static void actualCompactVariableShrink(Object receipt, long atlasEpoch) {
        int ax = (int)GeometryReflectionRangeConfig.ANCHOR_X, ay = (int)GeometryReflectionRangeConfig.ANCHOR_Y,
                az = (int)GeometryReflectionRangeConfig.ANCHOR_Z;
        Captured near = decodeCompact(1, 1, 4);
        int nearX=ax-8, nearY=ay-8, nearZ=az-8;
        translate(near.triangles(), nearX, nearY, nearZ);
        var nearResult = GeometryReflectionFarMeshSimplifier.simplify(receipt, atlasEpoch,
                near.triangles(), near.provenance(), nearX, nearY, nearZ);
        check(flagsEqual(near.triangles(), nearResult.triangles(), 6), "decoded near source keeps all shrink flags");

        Captured transition = decodeCompact(1, 1, 14);
        int transitionX=ax+40, transitionY=ay-8, transitionZ=az-8;
        translate(transition.triangles(), transitionX, transitionY, transitionZ);
        var transitionResult = GeometryReflectionFarMeshSimplifier.simplify(receipt, atlasEpoch,
                transition.triangles(), transition.provenance(), transitionX, transitionY, transitionZ);
        check(transitionResult.coarsenedQuads() == 1 && hasFlag(transitionResult.triangles()[0], 128),
                "decoded intermediate source receives transition tier");
        check(flagsEqual(transition.triangles(), transitionResult.triangles(), 6),
                "intermediate source preserves every U/V shrink sign");

        // A real compact-stream decoder fixture creates a 16x8 grid and a two-quad adjacent tail.
        // Every quad varies U/V shrink signs; the 260 triangles exercise two bounded union batches.
        Captured grid = decodeCompact(16, 8, 4);
        Captured tail = decodeCompact(1, 2, 4, 16, 0);
        Captured rows = concat(grid, tail);
        int farX=ax+104, farY=ay-24, farZ=az-8;
        translate(rows.triangles(), farX, farY, farZ);
        int sourceArea = (int)area(rows.triangles());
        var farResult = GeometryReflectionFarMeshSimplifier.simplify(receipt, atlasEpoch,
                rows.triangles(), rows.provenance(), farX, farY, farZ);
        check(farResult.sourceTriangles() == 260 && farResult.outputTriangles() == 4,
                "over-cap coplanar source is merged in bounded batches without dropping faces");
        check(farResult.mergedQuads() == 128, "two exact batches account for every possible adjacent merge");
        check((int)area(farResult.triangles()) == sourceArea, "batched strict union preserves total source coverage");
        check(farResult.triangles().length > 0 && hasFlag(farResult.triangles()[0], 64), "batched far result selects coarse shader path");
        for (float[] triangle : farResult.triangles()) for (int c = 0; c < 3; c++)
            check((((int)triangle[27 + c * 4]) & 6) == 0, "fully coarse representative UV clears only shrink signs");
    }

    private record Captured(float[][] triangles, GeometryReflectionMesh.QuadSource[] provenance) {}
    private static Captured decodeCompact(int rows, int columns, int x) {
        return decodeCompact(rows, columns, x, 0, 0);
    }
    private static Captured decodeCompact(int rows, int columns, int x, int rowOffset, int columnOffset) {
        ByteBuffer bytes = ByteBuffer.allocate(rows * columns * 80).order(ByteOrder.LITTLE_ENDIAN);
        for (int row = 0; row < rows; row++) for (int column = 0; column < columns; column++) {
            float y = row + rowOffset, z = column + columnOffset;
            float[][] points = {{x,y,z},{x,y+1,z},{x,y+1,z+1},{x,y,z+1}};
            int q = row * columns + column;
            for (int i = 0; i < 4; i++) {
                int hi = 0, lo = 0;
                for (int axis = 0; axis < 3; axis++) {
                    int packed = Math.round((points[i][axis] + 8) * 32768);
                    hi |= (packed >>> 10) << (axis * 10); lo |= (packed & 1023) << (axis * 10);
                }
                int uv = 0x40004000 | (((i + q) & 1) << 15) | ((((i + q) >>> 1) & 1) << 31);
                bytes.putInt(hi).putInt(lo).putInt(-1).putInt(uv)
                        .put((byte)240).put((byte)224).put((byte)0).put((byte)17);
            }
        }
        List<float[]> triangles = new ArrayList<>();
        List<GeometryReflectionMesh.QuadSource> tags = new ArrayList<>();
        GeometryReflectionMesh.append(bytes.flip(), 0, 0, 0, triangles, rows * columns * 2, true, tags);
        return new Captured(triangles.toArray(float[][]::new), tags.toArray(GeometryReflectionMesh.QuadSource[]::new));
    }
    private static Captured concat(Captured a, Captured b) {
        float[][] triangles = new float[a.triangles().length + b.triangles().length][];
        System.arraycopy(a.triangles(), 0, triangles, 0, a.triangles().length);
        System.arraycopy(b.triangles(), 0, triangles, a.triangles().length, b.triangles().length);
        GeometryReflectionMesh.QuadSource[] tags = new GeometryReflectionMesh.QuadSource[a.provenance().length + b.provenance().length];
        System.arraycopy(a.provenance(), 0, tags, 0, a.provenance().length);
        System.arraycopy(b.provenance(), 0, tags, a.provenance().length, b.provenance().length);
        return new Captured(triangles, tags);
    }
    private static void translate(float[][] triangles, int x, int y, int z) {
        for (float[] triangle : triangles) for (int c = 0; c < 3; c++) {
            triangle[c * 4] += x; triangle[c * 4 + 1] += y; triangle[c * 4 + 2] += z;
        }
    }
    private static boolean flagsEqual(float[][] source, float[][] output, int mask) {
        if (source.length != output.length) return false;
        for (int i = 0; i < source.length; i++) for (int c = 0; c < 3; c++)
            if ((((int)source[i][27 + c * 4]) & mask) != (((int)output[i][27 + c * 4]) & mask)) return false;
        return true;
    }
    private static double area(float[][] triangles) {
        double sum = 0;
        for (float[] t : triangles) {
            double ax=t[4]-t[0], ay=t[5]-t[1], az=t[6]-t[2];
            double bx=t[8]-t[0], by=t[9]-t[1], bz=t[10]-t[2];
            double cx=ay*bz-az*by, cy=az*bx-ax*bz, cz=ax*by-ay*bx;
            sum += Math.sqrt(cx*cx+cy*cy+cz*cz)*0.5;
        }
        return sum;
    }

    private static float[][] concat(float[][] a, float[][] b) {
        float[][] out = new float[a.length + b.length][];
        System.arraycopy(a, 0, out, 0, a.length); System.arraycopy(b, 0, out, a.length, b.length); return out;
    }
    private static float[][] wall(int[][] p) {
        int[][] indices = {{0, 1, 2}, {2, 3, 0}};
        float[][] result = new float[2][36];
        for (int t = 0; t < 2; t++) for (int c = 0; c < 3; c++) {
            int vertex = indices[t][c];
            for (int axis = 0; axis < 3; axis++) result[t][c * 4 + axis] = p[vertex][axis];
            result[t][12 + c * 4] = vertex == 0 || vertex == 3 ? 0 : 1;
            result[t][13 + c * 4] = vertex < 2 ? 0 : 1;
            result[t][14 + c * 4] = result[t][15 + c * 4] = .75f;
            result[t][24 + c * 4] = .8f; result[t][25 + c * 4] = .6f; result[t][26 + c * 4] = .4f;
        }
        return result;
    }
    private static boolean hasFlag(float[] triangle, int bit) {
        for (int c = 0; c < 3; c++) if ((((int)triangle[27 + c * 4]) & bit) != 0) return true;
        return false;
    }
    private static boolean same(float[] a, float[] b) {
        return java.util.Arrays.equals(a, b);
    }
    private static void check(boolean okay, String message) { if (!okay) throw new AssertionError(message); }
}
