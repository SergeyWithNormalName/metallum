package com.metallum.client.compat.sodium.mixin;

import com.metallum.client.lighting.reflection.geometry.*;
import net.caffeinemc.mods.sodium.client.render.chunk.UniformBufferManager;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.*;
import net.caffeinemc.mods.sodium.client.render.chunk.data.BuiltSectionInfo;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.Collection;

@Mixin(value = RenderRegionManager.class, remap = false)
abstract class GeometryReflectionUploadMixin {
    @Inject(method = "uploadResults", at = @At("RETURN"))
    private void metallum$publishGeometry(Collection<BuilderTaskOutput> accepted, UniformBufferManager uniforms, CallbackInfo ci) {

        for (BuilderTaskOutput result : accepted) if (result instanceof ChunkBuildOutput output) {
            if (GeometryReflectionRuntime.pagedSourcesEnabled()) {
                var access = (GeometryReflectionAccess.Output)output;
                var captured = access.metallum$terrainPageTake();
                var bounds = access.metallum$terrainBoundsTake();
                var scene = GeometryReflectionScene.global();
                var owner = (GeometryReflectionAccess.Section)output.section;
                GeometryReflectionTerrainPagePublisher.BoundsReceipt acceptedBounds = null;
                if (GeometryReflectionRuntime.sourceActive() && !output.section.isDisposed()) {
                    if (captured != null)
                        acceptedBounds = scene.publishTerrainPageCapture(captured, output.section, output.submitTime);
                    else {
                        acceptedBounds = scene.uncapturedTerrainPage(owner.metallum$geometryWorld(), output.section.getPosition().asLong(),
                                output.section, output.info == BuiltSectionInfo.EMPTY && output.meshes.isEmpty(), output.submitTime,
                                bounds);
                    }
                } else if (captured != null) {
                    scene.discardTerrainPageTask(captured.ticket());
                    captured.release();
                }
                owner.metallum$rememberAcceptedTerrainBounds(acceptedBounds);
                continue;
            }
            GeometryReflectionScene.Candidate candidate = ((GeometryReflectionAccess.Output)output).metallum$geometryTake();
            if (output.section.isDisposed() || !GeometryReflectionRuntime.sourceActive()) { GeometryReflectionScene.release(candidate); }
            else {
                GeometryReflectionScene scene = GeometryReflectionScene.global();
                if (candidate != null && scene.hasSyntheticEmptyOutputAuthority(candidate.stamp())) {
                    GeometryReflectionAccess.Section owner = (GeometryReflectionAccess.Section)output.section;
                    scene.completeSyntheticEmptyOutput(candidate.stamp(), output.section,
                            owner.metallum$geometryWorld(), owner.metallum$geometryKey(),
                            owner.metallum$geometryWorld() == candidate.stamp().world()
                                    && owner.metallum$geometryKey() == candidate.stamp().key());
                    continue;
                }
                if (candidate != null) {
                    var stamp = candidate.stamp();
                    var resident = GeometryReflectionGiInterop.residentSlot(output.section);
                    boolean current = GeometryReflectionScene.global().hasOrdinaryTaskOutputAuthority(stamp)
                            ? GeometryReflectionScene.global().ordinaryTaskOutputCurrent(stamp, output.section)
                            : resident != null
                            && stamp.sourceIdentity() instanceof com.metallum.client.gi.semantic.GiSemanticController.ReflectionSourceAuthority proof
                            && resident.metallum$getGiSemanticWorldIdentity() == stamp.world()
                            && resident.metallum$getGiSemanticSectionKey() == stamp.key()
                            && com.metallum.client.gi.semantic.GiSemanticController.global()
                                    .reflectionSourceCurrent(stamp.world(), stamp.key(), output.section, proof,
                                        stamp.issuedGiTask(), resident.metallum$getGiSemanticOwnerToken());
                    if (candidate.valid() && candidate.triangles().length == 0
                            && GeometryReflectionScene.global().loadedAirOutputCurrent(stamp, output.section)) current = true;
                    GeometryReflectionScene.global().publish(candidate, output.section, current);
                }
                else {
                    GeometryReflectionAccess.Section owner = (GeometryReflectionAccess.Section)output.section;
                    GeometryReflectionScene.global().invalidate(owner.metallum$geometryWorld(), owner.metallum$geometryKey());
                }
            }
        }
    }
}
