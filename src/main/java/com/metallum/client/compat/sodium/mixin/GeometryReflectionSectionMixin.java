package com.metallum.client.compat.sodium.mixin;

import com.metallum.client.lighting.reflection.geometry.*;
import java.util.List;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJob;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = RenderSection.class, remap = false)
abstract class GeometryReflectionSectionMixin implements GeometryReflectionAccess.Section {
    @Shadow @Final private List<ChunkJob> runningJobs;
    @Shadow private ChunkBuildOutput pendingBuildOutput;
    @Unique private Object metallum$geometryWorld;
    @Unique private long metallum$geometryKey;
    @Unique private long metallum$terrainMeshSubmitTime = Long.MIN_VALUE;
    @Unique private GeometryReflectionTerrainPagePublisher.BoundsReceipt metallum$acceptedTerrainBounds;
    public void metallum$geometryBind(Object world, long key) {
        if (this.metallum$geometryWorld != world || this.metallum$geometryKey != key) {
            this.metallum$acceptedTerrainBounds = null;
            this.metallum$terrainMeshSubmitTime = Long.MIN_VALUE;
        }
        this.metallum$geometryWorld = world;
        this.metallum$geometryKey = key;
    }
    public void metallum$rememberAcceptedTerrainBounds(GeometryReflectionTerrainPagePublisher.BoundsReceipt receipt) {
        this.metallum$acceptedTerrainBounds = receipt;
    }
    public GeometryReflectionTerrainPagePublisher.BoundsReceipt metallum$acceptedTerrainBounds() {
        return this.metallum$acceptedTerrainBounds;
    }
    public Object metallum$geometryWorld() { return this.metallum$geometryWorld; }
    public long metallum$geometryKey() { return this.metallum$geometryKey; }
    @Override
    public boolean metallum$geometryDisposed() {
        return ((RenderSection) (Object) this).isDisposed();
    }
    @Override
    public long metallum$geometryPositionKey() {
        return ((RenderSection) (Object) this).getPosition().asLong();
    }
    @Override
    public void metallum$noteTerrainMeshTask(int submitTime) {
        this.metallum$terrainMeshSubmitTime = submitTime;
    }
    @Override
    public boolean metallum$hasTerrainMeshTaskAt(int submitTime) {
        return this.metallum$terrainMeshSubmitTime == submitTime;
    }
    public boolean metallum$geometryHasPendingMesh() {
        return !this.runningJobs.isEmpty() || this.pendingBuildOutput != null;
    }
    @Inject(method = "delete()V", at = @At("HEAD"))
    private void metallum$removeGeometry(CallbackInfo ci) {
        this.metallum$acceptedTerrainBounds = null;
        GeometryReflectionScene.global().retireLoadedAirOwner(this);
        com.metallum.client.gi.semantic.GiSemanticController.global().retireReflectionSource(
                this.metallum$geometryWorld, this.metallum$geometryKey, this);
        GeometryReflectionScene.global().remove(this.metallum$geometryWorld, this.metallum$geometryKey, this);
    }
}
