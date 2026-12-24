package com.metallum.client.lighting.reflection.geometry;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.LidBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import java.util.Arrays;

/** Render-thread inventory of loaded chest owners and their current reflection geometry. */
public final class ChestReflectionSources {
    public static final int MAX_OWNERS=32, MAX_INSPECTED_BLOCK_ENTITIES_PER_COLUMN=64;
    public static final int COLUMNS_PER_FRAME=2, CAPTURES_PER_FRAME=2;
    private static final boolean PAGED = GeometryReflectionRuntime.pagedSourcesEnabled();
    private static final int HORIZONTAL_MARGIN = PAGED ? GeometryReflectionTerrainPagePublisher.HORIZONTAL_MARGIN : 0;
    private static final int VERTICAL_MARGIN = PAGED ? GeometryReflectionTerrainPagePublisher.VERTICAL_MARGIN : 0;
    // The chest census must cover every Geometry source cell or the presentation barrier never settles.
    private static final int COLUMN_WIDTH=GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS + 2 * HORIZONTAL_MARGIN;
    private static final int COLUMN_COUNT=COLUMN_WIDTH*COLUMN_WIDTH;
    private static final int SECTION_HEIGHT=GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS + 2 * VERTICAL_MARGIN;
    private static final int[][] COLUMN_PRIORITY_OFFSETS=createColumnPriorityOffsets();
    private static final float[][] EMPTY=new float[0][];
    private static ChestReflectionSources instance;
    private final Owner[] owners=new Owner[PAGED ? 128 : MAX_OWNERS];
    private final boolean[] classified=new boolean[COLUMN_COUNT], invalidColumn=new boolean[COLUMN_COUNT], dirtyColumn=new boolean[COLUMN_COUNT], eventColumn=new boolean[COLUMN_COUNT];
    private final ChestReflectionCapture capture=new ChestReflectionCapture();
    private ClientLevel world;
    private long atlas=-1;
    private int ox,oy,oz,cursor;
    private boolean originValid;
    private ChestReflectionSources() { }
    public static ChestReflectionSources global() { if(instance==null)instance=new ChestReflectionSources();return instance; }
    public static void clearIfInitialized() { if(instance!=null)instance.clear(); }
    /** Client block-entity event only; no texture/native/model access here. */
    public static void invalidateIfInitialized(ClientLevel level,BlockPos pos) {
        if(instance==null||instance.world!=level||!instance.originValid)return;
        int x=(pos.getX()>>4)-instance.ox,z=(pos.getZ()>>4)-instance.oz;
        if(x<0||x>=COLUMN_WIDTH||z<0||z>=COLUMN_WIDTH)return;
        int column=x+COLUMN_WIDTH*z;
        instance.eventColumn[column]=true;
        instance.invalidColumn[column]=true;
        instance.dirtyColumn[column]=true;
    }
    /** Column lifecycle removes scene receipts; inspect this exact column before re-certifying it. */
    public static void invalidateColumnIfInitialized(ClientLevel level,int sectionX,int sectionZ) {
        if(GeometryReflectionRuntime.profileMode()!=GeometryReflectionRuntime.ProfileMode.FULL
                ||instance==null||instance.world!=level||!instance.originValid)return;
        int x=sectionX-instance.ox,z=sectionZ-instance.oz;
        if(x<0||x>=COLUMN_WIDTH||z<0||z>=COLUMN_WIDTH)return;
        int column=x+COLUMN_WIDTH*z;
        instance.eventColumn[column]=true;
        instance.invalidColumn[column]=true;
        instance.dirtyColumn[column]=true;
    }
    /** Requested render-thread receipt only; no per-frame telemetry allocation. */
    public record Receipt(boolean initialized,int owners,int capturedOwners,int triangles,
            int classifiedColumns,int unknownColumns,long atlasEpoch,int localizedUnknownOwners) { }
    public static Receipt receiptIfInitialized() {
        if(instance==null)return new Receipt(false,0,0,0,0,0,-1,0);
        int count=0,captured=0,triangles=0,classified=0,unknown=0,localized=0;
        for(Owner owner:instance.owners)if(owner!=null){count++;if(owner.triangles!=null){
            triangles+=owner.triangles.length;
            if((int)owner.triangles[0][35]==ChestReflectionUnknownVolume.FLAG)localized++;else captured++;
        }}
        for(int i=0;i<COLUMN_COUNT;i++){if(instance.classified[i])classified++;if(instance.invalidColumn[i])unknown++;}
        return new Receipt(true,count,captured,triangles,classified,unknown,instance.atlas,localized);
    }
    private static final class Owner {
        BlockEntity entity;
        ChestBlockEntity partner;
        LevelChunk chunk;
        BlockState state;
        long key;
        int column,light,closedFrames;
        float openness, partnerOpenness;
        float[][] triangles;
        ChestReflectionCapture.Recipe recipe;
        boolean seen;
    }
    public void clear() { Arrays.fill(owners,null); Arrays.fill(classified,false); originValid=false;world=null;atlas=-1; }
    public void frame(ClientLevel level,double x,double y,double z) {
        GeometryReflectionScene scene=GeometryReflectionScene.global();
        if (GeometryReflectionModelCapture.directEntityTexturesActive()
                && !GeometryReflectionModelCapture.entityTextureArrayEnabled()) { clear(); return; }
        if(!GeometryReflectionRuntime.sourceActive()){clear();return;}
        int nx=((int)Math.floor(x)>>4)-GeometryReflectionRangeConfig.HALF_XZ_SECTIONS-HORIZONTAL_MARGIN;
        int ny=scene.originYForChestSources(y)-VERTICAL_MARGIN;
        int nz=((int)Math.floor(z)>>4)-GeometryReflectionRangeConfig.HALF_XZ_SECTIONS-HORIZONTAL_MARGIN;
        if(world!=level||atlas!=scene.atlasEpoch()||!originValid) {
            world=level;atlas=scene.atlasEpoch();ox=nx;oy=ny;oz=nz;originValid=true;cursor=0;
            Arrays.fill(owners,null);Arrays.fill(classified,false);Arrays.fill(invalidColumn,false);Arrays.fill(dirtyColumn,false);Arrays.fill(eventColumn,false);
        } else if(nx!=ox||ny!=oy||nz!=oz) {
            recenterInventory(nx,ny,nz);
        }
        scene.enableChestSources();
        // The old immutable field may still contain a leaving chest. Keep monitoring it
        // in the same32 slots until a coherent ACK retires that exact known source.
        pruneUnmonitoredOwners(scene,level);
        // Scan the complete reflection field with two non-forcing loaded-column lookups per frame.
        boolean priorityUsed=false;
        int previousColumn=-1;
        for(int i=0;i<(PAGED ? 16 : COLUMNS_PER_FRAME);i++) {
            int c=-1;
            if(GeometryReflectionRuntime.profileMode()==GeometryReflectionRuntime.ProfileMode.FULL) {
                c=nearestColumn(eventColumn,true,ox,oz,(int)Math.floor(x)>>4,(int)Math.floor(z)>>4,previousColumn);
                if(c>=0)eventColumn[c]=false;
            } else for(int j=0;j<COLUMN_COUNT;j++)if(eventColumn[j]){c=j;eventColumn[j]=false;break;}
            if(c<0&&(PAGED||!priorityUsed)&&GeometryReflectionRuntime.profileMode()==GeometryReflectionRuntime.ProfileMode.FULL) {
                c=nearestUnclassified(classified,ox,oz,(int)Math.floor(x)>>4,(int)Math.floor(z)>>4,previousColumn);
                priorityUsed=true;
            }
            if(c<0) {
                if(PAGED&&i>=COLUMNS_PER_FRAME)break;
                c=Math.floorMod(cursor++,COLUMN_COUNT);
                if(c==previousColumn&&COLUMN_COUNT>1
                        &&GeometryReflectionRuntime.profileMode()==GeometryReflectionRuntime.ProfileMode.FULL)
                    c=Math.floorMod(cursor++,COLUMN_COUNT);
            }
            inspect(c);
            previousColumn=c;
        }
        // Each cold admission emits three model poses; no per-angle recipe capture.
        int admissions=CAPTURES_PER_FRAME;
        float partialTick = PAGED ? Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false) : 0f;
        Vec3 cameraPosition = PAGED ? new Vec3(x, y, z) : null;
        for(int i=0;i<owners.length;i++) {
            Owner owner=owners[i];if(owner==null)continue;
            if(!valid(owner)) {
                scene.invalidateChest(level,owner.key); // Before losing the last exact monitor, including old out-of-field sources.
                owners[i]=null;
                if(owner.column>=0){invalidColumn[owner.column]=true;eventColumn[owner.column]=true;dirtyColumn[owner.column]=true;}
                continue;
            }
            var pos=owner.entity.getBlockPos();
            ChestBlockEntity partner=owner.entity instanceof ChestBlockEntity chest?partner(chest):null;
            int light=light(pos);if(partner!=null){int other=light(partner.getBlockPos());light=Math.max(light>>8,other>>8)*256+Math.max(light&255,other&255);}
            if (PAGED) {
                updateCurrentPose(owner, partner, light, partialTick, cameraPosition, scene.chestAtlasAvailable());
                continue;
            }
            boolean regular=owner.entity.getType()==BlockEntityTypes.CHEST
                    &&owner.entity instanceof ChestBlockEntity &&owner.entity.getBlockState().getBlock() instanceof ChestBlock;
            double distanceX=pos.getX()+.5-x,distanceY=pos.getY()+.5-y,distanceZ=pos.getZ()+.5-z;
            boolean distanceEligible=captureDistanceEligible(distanceX,distanceY,distanceZ);
            LidBlockEntity lid=(LidBlockEntity)owner.entity;
            boolean partnerResolved=chestPairResolved(owner.entity.getBlockState(), partner);
            if(owner.partner!=partner||owner.state!=owner.entity.getBlockState()||owner.light!=light) {
                scene.invalidateChest(level,owner.key); // Revoke before recipe/payload replacement.
                owner.partner=partner;owner.state=owner.entity.getBlockState();owner.light=light;
                owner.recipe=null;owner.triangles=null;owner.closedFrames=0;
                if(owner.column>=0)dirtyColumn[owner.column]=true;
            }
            boolean exactRecipeAvailable=owner.recipe!=null&&owner.recipe.closed()!=null;
            boolean closed=closedRecipeCurrent(regular,partnerResolved,exactRecipeAvailable,
                    isClosedPose(lid.getOpenNess(0f),lid.getOpenNess(1f),
                            partner==null?0f:partner.getOpenNess(0f),partner==null?0f:partner.getOpenNess(1f)));
            owner.closedFrames=closed?Math.min(2,owner.closedFrames+1):0;
            if(shouldCaptureRecipe(owner.recipe==null,distanceEligible,owner.column>=0,
                    scene.chestAtlasAvailable(),admissions>0)) {
                admissions--;
                try { owner.recipe=capture.recipe(owner.entity,new Vec3(x,y,z)); }
                catch(RuntimeException unsupported){owner.closedFrames=0;} // Unprovable envelope stays UNKNOWN; bounded retry.
            }
            float[][] desired=owner.recipe==null?null:owner.closedFrames==2&&owner.recipe.closed()!=null?owner.recipe.closed():owner.recipe.unknown();
            if(owner.triangles!=desired){
                scene.invalidateChest(level,owner.key);
                owner.triangles=desired;
                if(owner.column>=0)dirtyColumn[owner.column]=true;
            }
        }
        for(int c=0;c<COLUMN_COUNT;c++)if(dirtyColumn[c]&&classified[c]) { publish(c,scene);dirtyColumn[c]=false; }
    }

    private void updateCurrentPose(Owner owner, ChestBlockEntity partner, int light, float partialTick,
            Vec3 cameraPosition, boolean atlasAvailable) {
        BlockState state = owner.entity.getBlockState();
        float openness = ((LidBlockEntity) owner.entity).getOpenNess(partialTick);
        float partnerOpenness = partner == null ? 0f : partner.getOpenNess(partialTick);
        boolean ready = atlasAvailable && chestPairResolved(state, partner);
        if (ready && owner.triangles != null && owner.partner == partner && owner.state == state
                && owner.light == light && owner.openness == openness && owner.partnerOpenness == partnerOpenness) return;

        float[][] triangles = null;
        if (ready) {
            try {
                triangles = capture.captureCurrentPose(owner.entity, cameraPosition, partialTick);
            } catch (RuntimeException unsupported) {
                // An unverified renderer or incomplete paired owner cannot certify reflection geometry.
            }
        }
        if (owner.triangles != triangles && owner.column >= 0) dirtyColumn[owner.column] = true;
        owner.triangles = triangles;
        owner.partner = partner;
        owner.state = state;
        owner.light = light;
        owner.openness = openness;
        owner.partnerOpenness = partnerOpenness;
    }

    private static boolean chestPairResolved(BlockState state, ChestBlockEntity partner) {
        return partner != null || !state.hasProperty(ChestBlock.TYPE) || state.getValue(ChestBlock.TYPE) == ChestType.SINGLE;
    }
    private void recenterInventory(int nx,int ny,int nz) {
        boolean[] oldClassified=classified.clone(),oldInvalid=invalidColumn.clone(),oldEvents=eventColumn.clone();
        int oldX=ox,oldY=oy,oldZ=oz;
        int next=Math.floorMod(cursor,COLUMN_COUNT);
        int nextX=oldX+next%COLUMN_WIDTH-nx, nextZ=oldZ+next/COLUMN_WIDTH-nz;
        ox=nx;oy=ny;oz=nz;
        boolean full=GeometryReflectionRuntime.profileMode()==GeometryReflectionRuntime.ProfileMode.FULL;
        cursor=full&&nextX>=0&&nextX<COLUMN_WIDTH&&nextZ>=0&&nextZ<COLUMN_WIDTH
                ? nextX+COLUMN_WIDTH*nextZ : 0;
        Arrays.fill(classified,false);Arrays.fill(invalidColumn,false);Arrays.fill(dirtyColumn,false);Arrays.fill(eventColumn,false);
        for(int c=0;c<COLUMN_COUNT;c++) {
            int cx=ox+(c%COLUMN_WIDTH)-oldX,cz=oz+(c/COLUMN_WIDTH)-oldZ;
            // Preserve only overlapping columns and the same classified vertical band.
            if(cx>=0&&cx<COLUMN_WIDTH&&cz>=0&&cz<COLUMN_WIDTH){
                int previous=cx+COLUMN_WIDTH*cz;
                eventColumn[c]=full&&oldEvents[previous];
                if(ny==oldY) {
                    classified[c]=oldClassified[previous];
                    invalidColumn[c]=oldInvalid[previous];
                    dirtyColumn[c]=classified[c];
                }
            }
        }
    }
    static int nearestUnclassified(boolean[] classified,int ox,int oz,int cameraX,int cameraZ,int excluded) {
        return nearestColumn(classified,false,ox,oz,cameraX,cameraZ,excluded);
    }
    static int nearestColumn(boolean[] flags,boolean desired,int ox,int oz,int cameraX,int cameraZ,int excluded) {
        for(int[] offset:COLUMN_PRIORITY_OFFSETS) {
            int x=cameraX+offset[0]-ox,z=cameraZ+offset[1]-oz;
            if(x<0||x>=COLUMN_WIDTH||z<0||z>=COLUMN_WIDTH)continue;
            int column=x+COLUMN_WIDTH*z;
            if(column!=excluded&&flags[column]==desired)return column;
        }
        return -1;
    }
    private static int[][] createColumnPriorityOffsets() {
        int half=GeometryReflectionRangeConfig.HALF_XZ_SECTIONS+HORIZONTAL_MARGIN;
        int[][] offsets=new int[(2*half+1)*(2*half+1)][];int n=0;
        for(int z=-half;z<=half;z++)for(int x=-half;x<=half;x++)offsets[n++]=new int[]{x,z};
        Arrays.sort(offsets,java.util.Comparator.comparingInt((int[] p)->p[0]*p[0]+p[1]*p[1])
                .thenComparingInt(p->p[1]).thenComparingInt(p->p[0]));
        return offsets;
    }
    private void pruneUnmonitoredOwners(GeometryReflectionScene scene,Object identity) {
        for(int i=0;i<owners.length;i++) {
            Owner owner=owners[i];if(owner==null)continue;
            int cx=SectionPos.x(owner.key)-ox,cy=SectionPos.y(owner.key)-oy,cz=SectionPos.z(owner.key)-oz;
            boolean prepared=cx>=0&&cx<COLUMN_WIDTH&&cy>=0&&cy<SECTION_HEIGHT
                    &&cz>=0&&cz<COLUMN_WIDTH;
            owner.column=prepared?cx+COLUMN_WIDTH*cz:-1;
            if(!prepared&&!scene.needsPresentedChestMonitoring(identity,owner.key))owners[i]=null;
        }
    }
    static boolean isClosedPose(float previous,float current,float partnerPrevious,float partnerCurrent) {
        return previous==0f&&current==0f&&partnerPrevious==0f&&partnerCurrent==0f;
    }
    static boolean captureDistanceEligible(double x,double y,double z) {
        return x*x+y*y+z*z<64*64;
    }
    /** The 64-block radius bounds first capture; camera motion cannot revoke an already captured exact recipe. */
    static boolean closedRecipeCurrent(boolean regular,boolean partnerResolved,boolean exactRecipeAvailable,
            boolean settledClosedPose) {
        return regular&&partnerResolved&&exactRecipeAvailable&&settledClosedPose;
    }
    /** Keep expensive off-screen model capture bounded without coupling retained source validity to camera distance. */
    static boolean shouldCaptureRecipe(boolean recipeMissing,boolean distanceEligible,boolean prepared,
            boolean atlasAvailable,boolean budgetAvailable) {
        return recipeMissing&&distanceEligible&&prepared&&atlasAvailable&&budgetAvailable;
    }
    private boolean valid(Owner o) {
        BlockPos p=o.entity.getBlockPos();
        LevelChunk chunk=world.getChunkSource().getChunk(p.getX()>>4,p.getZ()>>4,ChunkStatus.FULL,false);
        return SectionPos.asLong(p)==o.key&&chunk==o.chunk&&!o.entity.isRemoved()&&o.entity.getLevel()==world
                &&chunk.getBlockEntities().get(p)==o.entity&&isOfficialChestFamily(o.entity);
    }
    private static boolean isOfficialChestFamily(BlockEntity entity) {
        return entity instanceof LidBlockEntity&&(entity.getType()==BlockEntityTypes.CHEST
                ||entity.getType()==BlockEntityTypes.TRAPPED_CHEST||entity.getType()==BlockEntityTypes.ENDER_CHEST);
    }
    private ChestBlockEntity partner(ChestBlockEntity entity) {
        BlockState state=entity.getBlockState();
        if(state.getValue(ChestBlock.TYPE)==ChestType.SINGLE)return null;
        BlockPos p=ChestBlock.getConnectedBlockPos(entity.getBlockPos(),state);
        LevelChunk chunk=world.getChunkSource().getChunk(p.getX()>>4,p.getZ()>>4,ChunkStatus.FULL,false);
        if(chunk==null)return null;
        BlockEntity be=chunk.getBlockEntities().get(p);
        if(!(be instanceof ChestBlockEntity chest)||chest.isRemoved()||chest.getType()!=entity.getType()
                ||!(chest.getBlockState().getBlock() instanceof ChestBlock))return null;
        BlockState other=chest.getBlockState();
        if(other.getValue(ChestBlock.TYPE)==ChestType.SINGLE||other.getValue(ChestBlock.TYPE)==state.getValue(ChestBlock.TYPE)
                ||other.getValue(ChestBlock.FACING)!=state.getValue(ChestBlock.FACING)
                ||!ChestBlock.getConnectedBlockPos(p,other).equals(entity.getBlockPos()))return null;
        return chest;
    }
    private int light(BlockPos p) {
        // Owner's column was proved loaded; double partner was checked by non-loading lookup.
        return world.getBrightness(LightLayer.BLOCK,p)*256+world.getBrightness(LightLayer.SKY,p);
    }
    private void inspect(int column) {
        int cx=ox+(column%COLUMN_WIDTH),cz=oz+(column/COLUMN_WIDTH);
        LevelChunk chunk=world.getChunkSource().getChunk(cx,cz,ChunkStatus.FULL,false);
        boolean invalid=chunk==null;int inspected=0;
        for(Owner owner:owners)if(owner!=null&&owner.column==column)owner.seen=false;
        if(chunk!=null)for(BlockEntity be:chunk.getBlockEntities().values()) {
            if(++inspected>MAX_INSPECTED_BLOCK_ENTITIES_PER_COLUMN){invalid=true;break;}
            int sy=be.getBlockPos().getY()>>4;if(sy<oy||sy>=oy+SECTION_HEIGHT)continue;
            if(!(be instanceof LidBlockEntity))continue;
            // Proven official chest model families can localize uncertainty; radiance remains regular-only.
            if(!isOfficialChestFamily(be)){invalid=true;continue;}
            Owner found=null;
            for(Owner owner:owners)if(owner!=null&&owner.entity==be){found=owner;break;}
            if(found==null) {
                int free=-1;for(int i=0;i<owners.length;i++)if(owners[i]==null){free=i;break;}
                if(free<0){invalid=true;continue;}
                found=new Owner();found.entity=be;found.chunk=chunk;found.state=be.getBlockState();
                found.key=SectionPos.asLong(be.getBlockPos());found.column=column;owners[free]=found;dirtyColumn[column]=true;
            }
            found.seen=true;
        }
        // If inventory exceeded its limit, do not falsely remove unseen owners or promote empty.
        if(!invalid)for(int i=0;i<owners.length;i++) {
            Owner owner=owners[i];if(owner!=null&&owner.column==column&&!owner.seen){
                GeometryReflectionScene.global().invalidateChest(world,owner.key);
                owners[i]=null;dirtyColumn[column]=true;
            }
        }
        if(!classified[column]||invalidColumn[column]!=invalid)dirtyColumn[column]=true;
        classified[column]=true;invalidColumn[column]=invalid;
        GeometryReflectionScene scene=GeometryReflectionScene.global();
        for(int y=0;y<SECTION_HEIGHT;y++)if(!scene.chestClassified(SectionPos.asLong(cx,oy+y,cz)))dirtyColumn[column]=true;
    }
    private void publish(int column,GeometryReflectionScene scene) {
        for(int y=0;y<SECTION_HEIGHT;y++) {
            long key=SectionPos.asLong(ox+(column%COLUMN_WIDTH),oy+y,oz+(column/COLUMN_WIDTH));
            boolean unknown=invalidColumn[column]||!PAGED&&!scene.chestAtlasAvailable();int count=0;
            for(Owner o:owners)if(o!=null&&o.key==key){if(o.triangles==null||!scene.chestAtlasAvailable())unknown=true;else count+=o.triangles.length;}
            float[][] payload=EMPTY;
            if(!unknown&&count>0) {
                payload=new float[count][];int n=0;
                for(Owner o:owners)if(o!=null&&o.key==key)for(float[] t:o.triangles)payload[n++]=t;
            }
            scene.chestSection(world,key,unknown?null:payload);
        }
    }
}
