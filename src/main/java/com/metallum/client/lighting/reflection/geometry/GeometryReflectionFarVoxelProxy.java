package com.metallum.client.lighting.reflection.geometry;

import net.minecraft.core.SectionPos;

/**
 * Unused-by-default experimental coarse far surface proxy. A populated
 * source-only 4-block cell may become one closed box, deliberately changing silhouettes, holes, and
 * first-hit distance. It is never occupancy or AIR.
 */
public final class GeometryReflectionFarVoxelProxy {
    static final int PROXY_FLAG = 256;
    static final int CELL_SIZE = 4;
    static final int TRIANGLES_PER_CELL = 12;
    public static final boolean ENABLED = Boolean.parseBoolean(
            System.getProperty("metallum.geometryReflection.farVoxelProxy", "false"));

    public record Stats(int sourceQuads, int solidPassQuads, int otherPassQuads, int cutoutQuads,
            int overlayQuads, int chestQuads, int entityQuads, int unknownQuads, int unsafeFlagQuads,
            int distanceNearQuads, int distanceTransitionQuads, int distanceFarQuads,
            int guardRejectedQuads, int proxyEligibleQuads, int cellCompatibilityVetoQuads, int proxiedCells,
            int proxiedSourceTriangles, int proxyTriangles) {
        public static Stats zero() { return new Stats(0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0); }
        public Stats plus(Stats b) {
            return new Stats(sourceQuads+b.sourceQuads, solidPassQuads+b.solidPassQuads,
                    otherPassQuads+b.otherPassQuads, cutoutQuads+b.cutoutQuads,
                    overlayQuads+b.overlayQuads, chestQuads+b.chestQuads, entityQuads+b.entityQuads,
                    unknownQuads+b.unknownQuads, unsafeFlagQuads+b.unsafeFlagQuads,
                    distanceNearQuads+b.distanceNearQuads, distanceTransitionQuads+b.distanceTransitionQuads,
                    distanceFarQuads+b.distanceFarQuads, guardRejectedQuads+b.guardRejectedQuads,
                    proxyEligibleQuads+b.proxyEligibleQuads, cellCompatibilityVetoQuads+b.cellCompatibilityVetoQuads,
                    proxiedCells+b.proxiedCells,
                    proxiedSourceTriangles+b.proxiedSourceTriangles, proxyTriangles+b.proxyTriangles);
        }
    }
    record Result(byte[] quadCellCodes, float[][] triangles, Stats stats) {}
    private static final Result DISABLED_RESULT = new Result(null,new float[0][],Stats.zero());

    private static final class Cell {
        int material = -1, quadCount;
        int minUBits,minVBits,maxUBits,maxVBits;
        int appearanceMeanCount;
        final int[][] distinctAppearanceMeans = new int[7][];
        boolean hasUvBounds;
        boolean unsafe;
        final float[] appearanceSums = new float[7];
    }
    private record Bounds(float minX,float minY,float minZ,float maxX,float maxY,float maxZ) {}
    private record UvBounds(int minU,int minV,int maxU,int maxV) {}

    private GeometryReflectionFarVoxelProxy() {}

    static Result transform(Object receipt, float[][] source, GeometryReflectionMesh.QuadSource[] provenance,
            int originX, int originY, int originZ, boolean sectionHasExternalGeometry) {
        int quads = provenance == null ? 0 : provenance.length;
        if (!ENABLED)
            return DISABLED_RESULT;
        if (source == null || provenance == null || source.length != quads * 2
                || !(receipt instanceof GeometryReflectionScene.Stamp stamp))
            return new Result(null, new float[0][], Stats.zero());

        Cell[] cells = new Cell[64];
        for (int i = 0; i < cells.length; i++) cells[i] = new Cell();
        byte[] quadCell = new byte[quads];
        java.util.Arrays.fill(quadCell, (byte)-1);
        int solid=0, other=0, cutout=0, overlay=0, chest=0, entity=0, unknown=0, unsafe=0;
        int near=0, transition=0, far=0, guardRejected=0, eligible=0, cellVeto=0;

        // `source` is already in the reflection volume's section-relative coordinate frame;
        // the supplied origin is the accepted cell's actual 16-block lower corner in that frame.
        int baseX = originX, baseY = originY, baseZ = originZ;
        for (int q = 0; q < quads; q++) {
            float[] a = source[q*2], b = source[q*2+1];
            GeometryReflectionMesh.QuadSource tag = provenance[q];
            if (a == null || b == null || a.length != 36 || b.length != 36 || tag == null) continue;
            Bounds bounds = bounds(a,b);
            if (bounds == null) continue;
            int flags = sourceFlags(a,b);
            UvBounds uvBounds=uvBounds(a,b);
            boolean solidPass = tag.solidPass();
            boolean opaque = ((tag.compactMaterial() >>> 1) & 3) == 0;
            boolean supported = supported(a,b);
            if (solidPass) solid++; else other++;
            if (!opaque) cutout++;
            if ((flags & 1) != 0) overlay++;
            if ((flags & 8) != 0) entity++;
            if ((flags & 16) != 0) chest++;
            if ((flags & 32) != 0) unknown++;
            if ((flags & ~(2|4)) != 0) unsafe++;
            double distance = aabbDistance(bounds.minX,bounds.minY,bounds.minZ,bounds.maxX,bounds.maxY,bounds.maxZ);
            if (distance < GeometryReflectionRangeConfig.FAR_SIMPLIFICATION_START_FROM_ANCHOR) near++;
            else if (distance < GeometryReflectionRangeConfig.FAR_SIMPLIFICATION_FULL_FROM_ANCHOR) transition++;
            else far++;

            int cellRange = intersectingCellRange(bounds, baseX, baseY, baseZ);
            if (cellRange < 0) continue;
            int x0=rangeValue(cellRange,0),x1=rangeValue(cellRange,1);
            int y0=rangeValue(cellRange,2),y1=rangeValue(cellRange,3);
            int z0=rangeValue(cellRange,4),z1=rangeValue(cellRange,5);
            boolean whollyContained = singleCell(bounds, baseX, baseY, baseZ, x0,x1,y0,y1,z0,z1);
            boolean eligibleSource = solidPass && opaque && supported && uvBounds!=null;
            int soleCell = whollyContained ? index(x0,y0,z0) : -1;
            boolean guard = whollyContained && proxyCellDistance(x0,y0,z0,baseX,baseY,baseZ)
                    >= 64.0;
            if (eligibleSource && whollyContained && !guard) guardRejected++;
            if (eligibleSource && guard) {
                eligible++;
                quadCell[q] = (byte)soleCell;
                Cell cell = cells[soleCell];
                if (cell.material < 0) cell.material = tag.compactMaterial();
                else if (cell.material != tag.compactMaterial()) { cell.unsafe = true; cellVeto++; }
                if (!cell.hasUvBounds) {
                    cell.minUBits=uvBounds.minU;cell.minVBits=uvBounds.minV;
                    cell.maxUBits=uvBounds.maxU;cell.maxVBits=uvBounds.maxV;cell.hasUvBounds=true;
                } else if(cell.minUBits!=uvBounds.minU||cell.minVBits!=uvBounds.minV
                        ||cell.maxUBits!=uvBounds.maxU||cell.maxVBits!=uvBounds.maxV) {
                    cell.unsafe=true;cellVeto++;
                }
                cell.quadCount++;
                addAppearance(cell.appearanceSums,a,b);
                rememberAppearanceMean(cell,a,b);
            } else {
                // Any source item that occupies/straddles a candidate voxel vetoes its box.
                for (int x=x0;x<=x1;x++)
                    for (int y=y0;y<=y1;y++)
                        for (int z=z0;z<=z1;z++) cells[index(x,y,z)].unsafe = true;
            }
        }

        if (sectionHasExternalGeometry || !ENABLED) {
            Stats stats = new Stats(quads,solid,other,cutout,overlay,chest,entity,unknown,unsafe,
                    near,transition,far,guardRejected,eligible,cellVeto,0,0,0);
            return new Result(quadCell,new float[0][],stats);
        }
        int proxyCells=0, proxySourceTriangles=0;
        for (Cell cell : cells) if (proxyWorthwhile(cell)) {
            proxyCells++;
            proxySourceTriangles += cell.quadCount * 2;
        }
        float[][] proxies = new float[proxyCells * TRIANGLES_PER_CELL][36];
        int write = 0;
        for (int x=0;x<4;x++) for (int y=0;y<4;y++) for (int z=0;z<4;z++) {
            int cellIndex=index(x,y,z); Cell cell=cells[cellIndex];
            if (proxyWorthwhile(cell)) {
                for (int q=0;q<quads;q++) if (quadCell[q] == (byte)cellIndex)
                    quadCell[q]=(byte)(cellIndex|0x40);
                write = emitBox(proxies,write,baseX+x*CELL_SIZE,baseY+y*CELL_SIZE,baseZ+z*CELL_SIZE,
                        cell.material,cell.appearanceSums,cell.quadCount*6);
            }
        }
        Stats stats = new Stats(quads,solid,other,cutout,overlay,chest,entity,unknown,unsafe,
                near,transition,far,guardRejected,eligible,cellVeto,proxyCells,proxySourceTriangles,
                proxyCells*TRIANGLES_PER_CELL);
        return new Result(quadCell,proxies,stats);
    }

    private static Bounds bounds(float[] a,float[] b) {
        float minX=Float.POSITIVE_INFINITY,minY=minX,minZ=minX;
        float maxX=Float.NEGATIVE_INFINITY,maxY=maxX,maxZ=maxX;
        for (int ti=0;ti<2;ti++) { float[] t=ti==0?a:b; for (int c=0;c<3;c++) {
            float x=t[c*4],y=t[c*4+1],z=t[c*4+2];
            if (!Float.isFinite(x)||!Float.isFinite(y)||!Float.isFinite(z)) return null;
            minX=Math.min(minX,x);minY=Math.min(minY,y);minZ=Math.min(minZ,z);
            maxX=Math.max(maxX,x);maxY=Math.max(maxY,y);maxZ=Math.max(maxZ,z);
        }}
        return new Bounds(minX,minY,minZ,maxX,maxY,maxZ);
    }
    private static int sourceFlags(float[] a,float[] b) {
        int flags=0;
        for (int ti=0;ti<2;ti++) { float[] t=ti==0?a:b; for (int c=0;c<3;c++) flags |= (int)t[27+c*4]; }
        return flags;
    }
    private static boolean supported(float[] a,float[] b) {
        for (int ti=0;ti<2;ti++) { float[] t=ti==0?a:b; for (int c=0;c<3;c++) {
            float encoded=t[27+c*4]; int flags=(int)encoded;
            if (!Float.isFinite(encoded)||encoded!=flags||(flags&~6)!=0) return false;
        }}
        return true;
    }
    private static UvBounds uvBounds(float[] a,float[] b) {
        float minU=Float.POSITIVE_INFINITY,minV=minU,maxU=Float.NEGATIVE_INFINITY,maxV=maxU;
        for(int ti=0;ti<2;ti++){float[] t=ti==0?a:b;for(int c=0;c<3;c++){
            float u=t[12+c*4],v=t[13+c*4];
            if(!Float.isFinite(u)||!Float.isFinite(v)||u<0f||u>1f||v<0f||v>1f)return null;
            minU=Math.min(minU,u);minV=Math.min(minV,v);maxU=Math.max(maxU,u);maxV=Math.max(maxV,v);
        }}
        return new UvBounds(Float.floatToRawIntBits(minU),Float.floatToRawIntBits(minV),
                Float.floatToRawIntBits(maxU),Float.floatToRawIntBits(maxV));
    }
    private static double aabbDistance(float minX,float minY,float minZ,float maxX,float maxY,float maxZ) {
        double dx=Math.max(Math.max(minX-GeometryReflectionRangeConfig.ANCHOR_X,0),GeometryReflectionRangeConfig.ANCHOR_X-maxX);
        double dy=Math.max(Math.max(minY-GeometryReflectionRangeConfig.ANCHOR_Y,0),GeometryReflectionRangeConfig.ANCHOR_Y-maxY);
        double dz=Math.max(Math.max(minZ-GeometryReflectionRangeConfig.ANCHOR_Z,0),GeometryReflectionRangeConfig.ANCHOR_Z-maxZ);
        return Math.sqrt(dx*dx+dy*dy+dz*dz);
    }
    private static double proxyCellDistance(int x,int y,int z,int baseX,int baseY,int baseZ) {
        return aabbDistance(baseX+x*CELL_SIZE,baseY+y*CELL_SIZE,baseZ+z*CELL_SIZE,
                baseX+(x+1)*CELL_SIZE,baseY+(y+1)*CELL_SIZE,baseZ+(z+1)*CELL_SIZE);
    }
    /** Packed 3-bit x0/x1/y0/y1/z0/z1, clipped to the current accepted section. */
    private static int intersectingCellRange(Bounds b,int bx,int by,int bz) {
        int x=axisRange(b.minX,b.maxX,bx), y=axisRange(b.minY,b.maxY,by), z=axisRange(b.minZ,b.maxZ,bz);
        return x<0||y<0||z<0 ? -1 : x | (y<<6) | (z<<12);
    }
    private static int axisRange(float min,float max,int base) {
        if (max < base || min > base+16) return -1;
        int lo=cellCoordinate(min,base,false), hi=cellCoordinate(max,base,max>min);
        lo=Math.max(0,Math.min(3,lo)); hi=Math.max(0,Math.min(3,hi));
        return lo<=hi ? lo | (hi<<3) : -1;
    }
    private static int rangeValue(int packed,int field) { return (packed >>> (field*3)) & 7; }
    private static int cellCoordinate(float value,int base,boolean upperExclusive) {
        double shifted=(double)value-base;
        if (upperExclusive) shifted=Math.nextDown(shifted);
        if (shifted>=16.0) return 3;
        if (shifted<0.0) return -1;
        return (int)Math.floor(shifted/CELL_SIZE);
    }
    private static boolean singleCell(Bounds b,int bx,int by,int bz,int x0,int x1,int y0,int y1,int z0,int z1) {
        if (x0!=x1||y0!=y1||z0!=z1) return false;
        return b.minX>=bx+x0*CELL_SIZE && b.maxX<=bx+(x0+1)*CELL_SIZE
                && b.minY>=by+y0*CELL_SIZE && b.maxY<=by+(y0+1)*CELL_SIZE
                && b.minZ>=bz+z0*CELL_SIZE && b.maxZ<=bz+(z0+1)*CELL_SIZE;
    }
    private static int index(int x,int y,int z) { return x*16+y*4+z; }
    private static void addAppearance(float[] sums,float[] a,float[] b) {
        int[] lanes={12,13,14,15,24,25,26};
        for(int i=0;i<lanes.length;i++) for(int c=0;c<3;c++)
            sums[i]+=a[lanes[i]+c*4]+b[lanes[i]+c*4];
    }
    private static void rememberAppearanceMean(Cell cell,float[] a,float[] b) {
        int[] lanes={12,13,14,15,24,25,26};
        for(int i=0;i<cell.appearanceMeanCount;i++) {
            boolean same=true;
            for(int lane=0;lane<lanes.length;lane++)
                same &= cell.distinctAppearanceMeans[i][lane]==Float.floatToRawIntBits(quadMean(a,b,lanes[lane]));
            if(same)return;
        }
        if(cell.appearanceMeanCount>=cell.distinctAppearanceMeans.length)return;
        int[] signature=new int[lanes.length];
        for(int lane=0;lane<lanes.length;lane++) signature[lane]=Float.floatToRawIntBits(quadMean(a,b,lanes[lane]));
        cell.distinctAppearanceMeans[cell.appearanceMeanCount++]=signature;
    }
    private static float quadMean(float[] a,float[] b,int base) {
        float mean=0f;
        for(int corner=0;corner<3;corner++) mean+=a[base+corner*4]/6f+b[base+corner*4]/6f;
        return mean;
    }
    private static boolean proxyWorthwhile(Cell cell) {
        // Heuristic screening guard only: varied post-coarsening appearance makes a cheap proxy
        // more plausible, but section-wide exact unions can cross cell boundaries. Paired
        // same-source selector-off versus selector-on output counts remain the cost acceptance gate.
        return !cell.unsafe && cell.material>=0 && cell.quadCount*2>TRIANGLES_PER_CELL
                && cell.appearanceMeanCount>=7;
    }
    private static int emitBox(float[][] output,int write,int x,int y,int z,int material,float[] sums,int vertexCount) {
        float[][] p={{x,y,z},{x+4,y,z},{x+4,y+4,z},{x,y+4,z},
                {x,y,z+4},{x+4,y,z+4},{x+4,y+4,z+4},{x,y+4,z+4}};
        int[][] faces={{0,3,2,1},{4,5,6,7},{0,4,7,3},{1,2,6,5},{0,1,5,4},{3,7,6,2}};
        int[] lanes={12,13,14,15,24,25,26};
        float[] mean=new float[lanes.length];
        for(int i=0;i<mean.length;i++) mean[i]=sums[i]/vertexCount;
        float emission=((material>>>3)&15)/15f;
        for(int[] face:faces) {
            int[][] tri={{face[0],face[1],face[2]},{face[2],face[3],face[0]}};
            for(int[] vertices:tri) {
                float[] words=new float[36]; words[7]=emission;
                for(int c=0;c<3;c++) {
                    int v=vertices[c];
                    words[c*4]=p[v][0]; words[c*4+1]=p[v][1]; words[c*4+2]=p[v][2];
                    for(int lane=0;lane<lanes.length;lane++) words[lanes[lane]+c*4]=mean[lane];
                    words[27+c*4]=PROXY_FLAG;
                }
                output[write++]=words;
            }
        }
        return write;
    }
}
