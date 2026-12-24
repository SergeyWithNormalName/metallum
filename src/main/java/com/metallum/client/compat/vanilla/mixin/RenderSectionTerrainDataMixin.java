package com.metallum.client.compat.vanilla.mixin;

import com.metallum.client.compat.vanilla.VanillaTerrainSectionData;
import com.metallum.client.compat.vanilla.VanillaVisibleTerrain;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import com.metallum.client.gi.live.GiLiveRuntime;
import com.metallum.client.gi.semantic.GiSemanticController;
import com.metallum.client.lighting.AdvancedLightRegistry;
import com.metallum.client.lighting.AdvancedLightingRuntime;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionScene;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionTerrainPagePublisher;
import org.jspecify.annotations.Nullable;
import com.metallum.client.voxel.VoxelClipmapController;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import java.util.concurrent.atomic.AtomicReference;
import org.spongepowered.asm.mixin.Final;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(SectionRenderDispatcher.RenderSection.class)
abstract class RenderSectionTerrainDataMixin implements VanillaVisibleTerrain.VisibleMesh {
    @Shadow public abstract long getSectionNode();
    @Shadow @Final public AtomicReference<SectionMesh> sectionMesh;
    @Unique private VanillaTerrainSectionData metallum$residentTerrainData;
    @Unique private SectionMesh metallum$knownMesh;
    @Unique private int metallum$reflectionSubmit;
    @Unique private GeometryReflectionTerrainPagePublisher.@Nullable BoundsReceipt metallum$reflectionBounds;

    @Override
    public GeometryReflectionTerrainPagePublisher.@Nullable BoundsReceipt metallum$reflectionBounds() {
        return this.sectionMesh.get() == metallum$knownMesh ? metallum$reflectionBounds : null;
    }

    @Override
    public int metallum$visibleReceiverFlags() {
        var mesh = this.sectionMesh.get();
        if (mesh == CompiledSectionMesh.EMPTY) return 0;
        return mesh == metallum$knownMesh && metallum$residentTerrainData != null
                ? metallum$residentTerrainData.receiverFlags() : -1;
    }

    @Inject(method = "createCompileTask", at = @At("RETURN"))
    private void metallum$stampSection(RenderSectionRegion region, CallbackInfoReturnable<Object> ci) {
        if (region == null || !(ci.getReturnValue() instanceof VanillaTerrainSectionData.TicketSlot slot)) return;
        boolean lighting = AdvancedLightingRuntime.shouldCollect();
        boolean reflections = GeometryReflectionRuntime.computeSourcesActive();
        if (!lighting && !reflections) return;
        var world = VanillaTerrainSectionData.level(region);
        var dimension = world.dimension().identifier().toString();
        long key = getSectionNode();
        var lights = AdvancedLightRegistry.global();
        if (lighting) lights.observeHook(AdvancedLightRegistry.Hook.STATIC_TASK);
        int submit = ++metallum$reflectionSubmit;
        var reflection = reflections
                ? GeometryReflectionScene.global().beginTerrainPageTask(world, key, this, submit) : null;
        slot.metallum$setTerrainTickets(new VanillaTerrainSectionData.Tickets(
                lighting ? lights.beginSectionTask(world, dimension, key) : null,
                lighting ? VoxelClipmapController.global().beginSectionTask(world, dimension, key) : null,
                lighting && GiLiveRuntime.isRequested() ? GiSemanticController.global().beginSectionTask(world, dimension, key) : null,
                submit, reflection
        ));
    }

    @Inject(method = "setSectionMesh", at = @At("RETURN"))
    private void metallum$publishUploadedTerrain(SectionMesh mesh, CallbackInfoReturnable<SectionMesh> ci) {
        if (mesh instanceof VanillaTerrainSectionData.Slot slot) {
            var data = slot.metallum$takeTerrainData();
            if (data == null) return;
            Minecraft.getInstance().execute(() -> {
                if (this.sectionMesh.get() != mesh || this.getSectionNode() != data.key()) {
                    data.discard();
                    return;
                }
                data.publish(this.getSectionNode());
                if (GeometryReflectionRuntime.computeSourcesActive()) {
                    metallum$reflectionBounds = data.reflection().publish(data.world(), data.key(), this);
                } else {
                    metallum$reflectionBounds = null;
                    data.reflection().discard();
                }
                if (metallum$residentTerrainData != null) metallum$residentTerrainData.retire();
                metallum$residentTerrainData = data;
                metallum$knownMesh = mesh;
            });
        }
    }

    @Inject(method = "releaseSectionMesh", at = @At("HEAD"))
    private void metallum$discardCancelledTerrain(SectionMesh mesh, CallbackInfo ci) {
        if (mesh instanceof VanillaTerrainSectionData.Slot slot) {
            var data = slot.metallum$takeTerrainData();
            if (data != null) data.discard();
        }
    }

    @Inject(method = "reset", at = @At("HEAD"))
    private void metallum$retireSection(CallbackInfo ci) {
        Minecraft.getInstance().execute(() -> {
            if (metallum$residentTerrainData != null) {
                var retired = metallum$residentTerrainData;
                GeometryReflectionScene.global().remove(retired.world(), retired.key(), this);
                retired.retire();
                metallum$residentTerrainData = null;
                metallum$knownMesh = null;
                metallum$reflectionBounds = null;
            }
        });
    }
}
