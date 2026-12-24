package com.metallum.client.compat.sodium.mixin;

import com.metallum.client.lighting.reflection.geometry.*;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildContext;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderMeshingTask;
import net.caffeinemc.mods.sodium.client.world.cloned.ChunkRenderContext;
import net.caffeinemc.mods.sodium.client.util.task.CancellationToken;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = ChunkBuilderMeshingTask.class, remap = false)
abstract class GeometryReflectionTaskMixin implements GeometryReflectionAccess.Task {
    @Shadow @Final private ChunkRenderContext renderContext;
    @Unique private GeometryReflectionScene.Stamp metallum$geometryStamp;
    @Unique private GeometryReflectionTerrainPagePublisher.Ticket metallum$pageTicket;
    @Unique private GeometryReflectionTerrainPagePublisher.BoundsTicket metallum$boundsTicket;
    public void metallum$terrainPageTicket(GeometryReflectionTerrainPagePublisher.Ticket ticket) {
        this.metallum$pageTicket = ticket;
    }
    public boolean metallum$hasTerrainPageTicket() { return this.metallum$pageTicket != null; }
    public void metallum$terrainBoundsTicket(GeometryReflectionTerrainPagePublisher.BoundsTicket ticket) {
        this.metallum$boundsTicket = ticket;
    }
    public void metallum$geometryStamp(GeometryReflectionScene.Stamp stamp) {
        if (stamp != null) {
            ChunkBuilderMeshingTask task = (ChunkBuilderMeshingTask)(Object)this;
            this.metallum$geometryStamp = GeometryReflectionScene.global().bindOrdinaryTaskStamp(stamp,
                    task, task.getRenderSection(), metallum$geometryContextOriginKey());
        } else this.metallum$geometryStamp = null;
    }
    public GeometryReflectionScene.Stamp metallum$geometryStamp() { return this.metallum$geometryStamp; }
    public long metallum$geometryContextOriginKey() {
        return this.renderContext == null ? Long.MIN_VALUE : this.renderContext.getOrigin().asLong();
    }
    @Inject(method = "execute(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildContext;Lnet/caffeinemc/mods/sodium/client/util/task/CancellationToken;)Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildOutput;", at = @At("HEAD"))
    private void metallum$beginGeometry(ChunkBuildContext context, CancellationToken cancel, CallbackInfoReturnable<ChunkBuildOutput> cir) {
        // Always replace the thread-local; a cancelled/throwing earlier job cannot leak its epoch.
        GeometryReflectionScene.PAGE_BUILD_TICKET.remove();
        if (this.metallum$pageTicket != null)
            GeometryReflectionScene.PAGE_BUILD_TICKET.set(this.metallum$pageTicket);
        GeometryReflectionScene.PAGE_BOUNDS_TICKET.remove();
        if (this.metallum$boundsTicket != null)
            GeometryReflectionScene.PAGE_BOUNDS_TICKET.set(this.metallum$boundsTicket);
        if (this.metallum$geometryStamp == null) GeometryReflectionScene.BUILD_STAMP.remove();
        else if (!GeometryReflectionScene.global().ordinaryTaskStampCurrent(this.metallum$geometryStamp,
                ((ChunkBuilderMeshingTask)(Object)this).getRenderSection(), metallum$geometryContextOriginKey())) {
            GeometryReflectionScene.global().discard(this.metallum$geometryStamp);
            GeometryReflectionScene.BUILD_STAMP.remove();
        } else GeometryReflectionScene.BUILD_STAMP.set(this.metallum$geometryStamp.withIssuedGiTask(
                GeometryReflectionGiInterop.issuedTask((Object)this)));
    }
    @Inject(method = "execute(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildContext;Lnet/caffeinemc/mods/sodium/client/util/task/CancellationToken;)Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/ChunkBuildOutput;", at = @At("RETURN"))
    private void metallum$endGeometry(ChunkBuildContext context, CancellationToken cancel, CallbackInfoReturnable<ChunkBuildOutput> cir) {
        if (cir.getReturnValue() == null) {
            var scene = GeometryReflectionScene.global();
            scene.discard(this.metallum$geometryStamp);
            scene.discardTerrainPageTask(this.metallum$pageTicket);
        }
        GeometryReflectionScene.BUILD_STAMP.remove();
        GeometryReflectionScene.PAGE_BUILD_TICKET.remove();
        GeometryReflectionScene.PAGE_BOUNDS_TICKET.remove();
    }
}
