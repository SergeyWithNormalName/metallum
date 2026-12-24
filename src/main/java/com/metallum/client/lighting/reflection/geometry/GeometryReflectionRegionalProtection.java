package com.metallum.client.lighting.reflection.geometry;

import net.minecraft.core.SectionPos;
import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.Map;

/** Immutable sparse guard BVH. Same flag32/9-vector primitive ABI; independent fragment buffer10. */
public final class GeometryReflectionRegionalProtection {
    public static final int BUFFER_SLOT = 10;
    public static final int SUPPRESS_OTHER_MODELS = 1;
    public static final int SUPPRESS_LOCAL_PLAYER = 2;
    public static final int SUPPRESS_ALL_MODELS = SUPPRESS_OTHER_MODELS | SUPPRESS_LOCAL_PLAYER;
    public static final long MODEL_MASK_BYTE_OFFSET = 6L * Float.BYTES;
    // Only sources whose compact [-8,24) extent intersects the immutable 8x4x8 backing.
    public static final int MAX_GUARDS = (GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS + 2)
            * (GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS + 2)
            * (GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS + 2);
    public static final int MAX_FLOATS = (GeometryReflectionBvh.HEADER_VECTORS
            + MAX_GUARDS * (2 * GeometryReflectionBvh.NODE_VECTORS + GeometryReflectionBvh.TRIANGLE_VECTORS)) * 4;
    private final GeometryReflectionScene.Snapshot backing;
    private final long revision;
    private final long[] keys;
    private final float[] packed;
    private final boolean supported;
    private final boolean displayOnlyStale;
    private final Map<Long, ExactGuard> exactGuards;

    /** Immutable exact current source witnesses for a cell absent from this backing. */
    record ExactGuard(GeometryReflectionScene.Candidate source, float[][] chests,
            GeometryReflectionCellBounds bounds) { }

    GeometryReflectionRegionalProtection(GeometryReflectionScene.Snapshot backing, long revision,
            List<Long> keys, boolean supported) {
        this(backing, revision, keys, supported, false);
    }
    GeometryReflectionRegionalProtection(GeometryReflectionScene.Snapshot backing, long revision,
            List<Long> keys, boolean supported, boolean displayOnlyStale) {
        this(backing, revision, keys, supported, displayOnlyStale, Map.of());
    }
    GeometryReflectionRegionalProtection(GeometryReflectionScene.Snapshot backing, long revision,
            List<Long> keys, boolean supported, boolean displayOnlyStale, Map<Long, ExactGuard> exactGuards) {
        this.backing=backing; this.revision=revision; this.supported=supported && keys.size()<=MAX_GUARDS;
        this.displayOnlyStale=displayOnlyStale;
        this.exactGuards=Map.copyOf(exactGuards);
        this.keys=keys.stream().mapToLong(Long::longValue).toArray();
        if (!this.supported) { packed=null; return; }
        float[][] boxes = new float[keys.size()][];
        for(int i=0;i<boxes.length;i++) {
            long key=keys.get(i);
            ExactGuard exact=this.exactGuards.get(key);
            boxes[i]=guardPrimitive(key, exact == null ? null : exact.bounds());
        }
        packed=GeometryReflectionBvh.build(boxes,backing.storageOriginX()*16,
                backing.storageOriginY()*16,backing.storageOriginZ()*16,
                new boolean[GeometryReflectionRangeConfig.COVERAGE_CELLS],revision);
    }
    private float[] guardPrimitive(long key, GeometryReflectionCellBounds bounds) {
        float dx = (SectionPos.x(key) - backing.storageOriginX()) * 16f;
        float dy = (SectionPos.y(key) - backing.storageOriginY()) * 16f;
        float dz = (SectionPos.z(key) - backing.storageOriginZ()) * 16f;
        float[] box = new float[36];
        if (bounds == null) {
            box[0] = dx - 8f; box[1] = dy - 8f; box[2] = dz - 8f;
            box[4] = dx + 24f; box[5] = dy + 24f; box[6] = dz + 24f;
        } else {
            // Expand the exact envelope to cover float translation and grazing ray arithmetic.
            final float margin = 0.0001f;
            box[0] = Math.nextDown(dx + bounds.minX() - margin);
            box[1] = Math.nextDown(dy + bounds.minY() - margin);
            box[2] = Math.nextDown(dz + bounds.minZ() - margin);
            box[4] = Math.nextUp(dx + bounds.maxX() + margin);
            box[5] = Math.nextUp(dy + bounds.maxY() + margin);
            box[6] = Math.nextUp(dz + bounds.maxZ() + margin);
        }
        box[8] = box[0]; box[9] = box[1]; box[10] = box[2];
        box[35] = 32f;
        return box;
    }
    Map<Long, ExactGuard> exactGuards() { return exactGuards; }
    public boolean supported(){return supported;}
    /** Empty FULL-profile guard plan that leaves a bounded, previously ACKed packet visible. */
    public boolean displayOnlyStale(){return displayOnlyStale;}
    public int guardCount(){return keys.length;}
    boolean matchesKeys(List<Long> expected) {
        if(expected.size()!=keys.length)return false;
        for(int i=0;i<keys.length;i++)if(keys[i]!=expected.get(i))return false;
        return true;
    }
    long[] guardKeys(){return keys.clone();}
    public long revision(){return revision;}
    public GeometryReflectionScene.Snapshot backing(){return backing;}
    public long byteLength(){return packed==null?0:packed.length*4L;}
    /** Deterministic section coordinates for sparse transition ACK diagnostics only. */
    public String guardSections(){
        StringBuilder result=new StringBuilder(keys.length*12).append('[');
        for(int i=0;i<keys.length;i++){if(i>0)result.append(';');result.append(SectionPos.x(keys[i])).append(',')
                .append(SectionPos.y(keys[i])).append(',').append(SectionPos.z(keys[i]));}
        return result.append(']').toString();
    }
    public void copyTo(MemorySegment target){
        if(!supported||target.byteSize()<byteLength())throw new IllegalArgumentException("invalid regional guard upload");
        MemorySegment.copy(MemorySegment.ofArray(packed),0,target,0,byteLength());
    }
    public float[] packedCopy(){return packed==null?null:packed.clone();}
    boolean covers(long key){for(long k:keys)if(k==key)return true;return false;}
    static boolean intersectsBacking(GeometryReflectionScene.Snapshot b,long key){
        int x=SectionPos.x(key),y=SectionPos.y(key),z=SectionPos.z(key);
        return x>=b.storageOriginX()-1&&x<=b.storageOriginX()+GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS
                &&y>=b.storageOriginY()-1&&y<=b.storageOriginY()+GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS
                &&z>=b.storageOriginZ()-1&&z<=b.storageOriginZ()+GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
    }
    static boolean compactBounds(GeometryReflectionCellBounds b){
        return b!=null&&b.known()&&(b.empty()||b.minX()>=-8f&&b.minY()>=-8f&&b.minZ()>=-8f
                &&b.maxX()<24f&&b.maxY()<24f&&b.maxZ()<24f);
    }
    static boolean compactTriangles(float[][] triangles){
        if(triangles==null)return false;
        for(float[] t:triangles){if(t==null||t.length!=36)return false;
            for(int v=0;v<3;v++)for(int a=0;a<3;a++){
                float x=t[v*4+a];if(!Float.isFinite(x)||x< -8f||x>=24f)return false;
            }}return true;
    }
}
