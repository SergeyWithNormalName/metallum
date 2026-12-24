package com.metallum.client.lighting.reflection.geometry;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.object.chest.ChestModel;
import net.minecraft.client.renderer.OrderedSubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.ChestRenderer;
import net.minecraft.client.renderer.blockentity.state.ChestRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.Vec3;

/** Official extract+submit+baked emission recipe for renderer-equivalent off-screen sources.
 * This is not a claim that an off-screen source was part of the culled raster list. */
public final class ChestReflectionCapture {
    private final Collector collector = new Collector();
    private final PoseStack poses = new PoseStack();
    private final CameraRenderState camera = new CameraRenderState();
    public record Recipe(float[][] closed,float[][] unknown) { }
    public float[][] capture(ChestBlockEntity chest, Vec3 cameraPosition) {
        return emit(chest,cameraPosition,null,false);
    }

    /** Uses the same interpolated model pose as the world extractor, including off-screen chests. */
    float[][] captureCurrentPose(net.minecraft.world.level.block.entity.BlockEntity chest,
            Vec3 cameraPosition, float partialTick) {
        return emit(chest, cameraPosition, null, false, partialTick, true);
    }
    /** Hypothetical poses bound uncertainty only; only settled regular closed owners can use closed radiance. */
    public Recipe recipe(net.minecraft.world.level.block.entity.BlockEntity chest,Vec3 cameraPosition) {
        if(!(chest instanceof net.minecraft.world.level.block.entity.LidBlockEntity))
            throw new IllegalArgumentException("unsupported non-lid owner");
        float[][] zero=emit(chest,cameraPosition,0f,true);
        float[][] half=emit(chest,cameraPosition,.5f,true);
        float[][] full=emit(chest,cameraPosition,1f,true);
        float[][] closed=zero;
        for(float[] t:zero)for(int v=0;v<3;v++)for(int axis=0;axis<3;axis++)
            if(t[v*4+axis]<-1e-5f||t[v*4+axis]>16.00001f)closed=null;
        return new Recipe(closed,new float[][]{ChestReflectionUnknownVolume.sweep(zero,half,full)});
    }
    private float[][] emit(net.minecraft.world.level.block.entity.BlockEntity chest,Vec3 cameraPosition,
            Float hypotheticalOpen,boolean envelope) {
        return emit(chest, cameraPosition, hypotheticalOpen, envelope, 0f, false);
    }

    @SuppressWarnings({"rawtypes","unchecked"})
    private float[][] emit(net.minecraft.world.level.block.entity.BlockEntity chest, Vec3 cameraPosition,
            Float hypotheticalOpen, boolean envelope, float partialTick, boolean exactWorldPose) {
        // ChestRenderer.extract calls ChestBlock.combine, which reads the connected block.
        // Prove both columns already cached before that official recipe; never force-load.
        requireLoadedRecipe(chest);
        var generic = Minecraft.getInstance().getBlockEntityRenderDispatcher().getRenderer(chest);
        if (generic == null || generic.getClass()!=ChestRenderer.class
                || !exactWorldPose && !generic.shouldRender(chest,cameraPosition))
            throw new IllegalArgumentException("non-vanilla chest renderer");
        ChestRenderer renderer=(ChestRenderer)generic;
        ChestRenderState state=renderer.createRenderState();
        renderer.extractRenderState(chest,state,partialTick,cameraPosition,null);
        if (hypotheticalOpen != null) state.open=rendererInputForModelOpen(hypotheticalOpen);
        else if (!exactWorldPose && state.open != 0f) throw new IllegalArgumentException("unsettled chest pose");
        // The paged directory indexes actual bounds, including a lid protruding into a neighbor.
        if (envelope || exactWorldPose) collector.vertices.resetEnvelopeEmission();
        else collector.vertices.reset();
        collector.models=0;
        var pos=chest.getBlockPos();
        poses.pushPose();poses.translate(pos.getX()&15,pos.getY()&15,pos.getZ()&15);
        camera.pos=cameraPosition;
        try {
            renderer.submit(state,poses,collector,camera);
            if(collector.models!=1)throw new IllegalArgumentException("unsupported chest submission topology");
            return collector.vertices.finish();
        } finally {
            poses.popPose();collector.vertices.reset(); // Results own immutable records; sink retains no sample array.
        }
    }
    /** ChestRenderer.submit applies 1-(1-open)^3 before ChestModel.setupAnim. */
    static float rendererInputForModelOpen(float modelOpen) {
        if(!Float.isFinite(modelOpen)||modelOpen<0||modelOpen>1)throw new IllegalArgumentException("invalid model pose");
        return (float)(1.0-Math.cbrt(1.0-modelOpen));
    }
    private static void requireLoadedRecipe(net.minecraft.world.level.block.entity.BlockEntity chest) {
        if(!(chest.getLevel() instanceof net.minecraft.client.multiplayer.ClientLevel level))
            throw new IllegalArgumentException("non-client chest owner");
        var pos=chest.getBlockPos();
        if(level.getChunkSource().getChunk(pos.getX()>>4,pos.getZ()>>4,
                net.minecraft.world.level.chunk.status.ChunkStatus.FULL,false)==null)
            throw new IllegalArgumentException("unloaded chest owner");
        var state=chest.getBlockState();
        if(state.getBlock() instanceof net.minecraft.world.level.block.ChestBlock
                &&state.getValue(net.minecraft.world.level.block.ChestBlock.TYPE)
                !=net.minecraft.world.level.block.state.properties.ChestType.SINGLE) {
            var other=net.minecraft.world.level.block.ChestBlock.getConnectedBlockPos(pos,state);
            if(level.getChunkSource().getChunk(other.getX()>>4,other.getZ()>>4,
                    net.minecraft.world.level.chunk.status.ChunkStatus.FULL,false)==null)
                throw new IllegalArgumentException("unloaded connected chest column");
        }
    }
    private static final class Collector extends SubmitNodeCollection implements SubmitNodeCollector {
        private final ChestReflectionVertices vertices=new ChestReflectionVertices();
        int models;
        @Override public OrderedSubmitNodeCollector order(int order) { return this; }
        @Override public <S> void submitModel(Model<? super S> model,S state,PoseStack pose,RenderType type,
                int light,int overlay,int color,TextureAtlasSprite sprite,int outline,
                ModelFeatureRenderer.CrumblingOverlay breaking) {
            if(model.getClass()!=ChestModel.class||sprite==null||breaking!=null||outline!=0
                    ||type.pipeline()!=net.minecraft.client.renderer.RenderPipelines.ENTITY_CUTOUT_CULL
                    ||!sprite.atlasLocation().equals(net.minecraft.client.renderer.Sheets.CHEST_SHEET))
                throw new IllegalArgumentException("unsupported chest material/atlas/decal");
            models++;
            // Same order as ModelFeatureRenderer.prepareModel: saved transform, sprite.wrap,
            // setupAnim and renderToBuffer. Immediate emission is isolated from ordinary submit queues.
            try { model.setupAnim(state);model.renderToBuffer(pose,sprite.wrap(vertices),light,overlay,color); }
            finally { model.resetPose(); }
        }
    }
}
