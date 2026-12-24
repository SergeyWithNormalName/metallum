package com.metallum.client.compat.sodium.mixin;

import com.metallum.client.lighting.reflection.geometry.*;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.data.*;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.*;
import net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.data.TranslucentData;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import java.util.*;

/** Copy while worker-owned native mesh bytes are alive; only accepted upload publishes them. */
@Mixin(value = ChunkBuildOutput.class, remap = false)
abstract class GeometryReflectionOutputMixin implements GeometryReflectionAccess.Output {
    @Unique private GeometryReflectionScene.Candidate metallum$geometryCandidate;
    @Unique private GeometryReflectionTerrainPagePublisher.Capture metallum$pageCapture;
    @Unique private GeometryReflectionTerrainPagePublisher.BoundsReceipt metallum$boundsReceipt;
    public GeometryReflectionScene.Candidate metallum$geometryTake() {
        GeometryReflectionScene.Candidate candidate = this.metallum$geometryCandidate;
        this.metallum$geometryCandidate = null; return candidate;
    }
    public GeometryReflectionTerrainPagePublisher.Capture metallum$terrainPageTake() {
        var capture = this.metallum$pageCapture;
        this.metallum$pageCapture = null;
        return capture;
    }
    public GeometryReflectionTerrainPagePublisher.BoundsReceipt metallum$terrainBoundsTake() {
        var receipt = this.metallum$boundsReceipt;
        this.metallum$boundsReceipt = null;
        return receipt;
    }
    @Inject(method = "<init>", at = @At("RETURN"))
    private void metallum$captureGeometry(RenderSection section, int time, TranslucentData translucent,
            BuiltSectionInfo info, Map<TerrainRenderPass, BuiltSectionMeshParts> meshes, boolean blocking, CallbackInfo ci) {
        if (!GeometryReflectionRuntime.sourceActive()) return;
        GeometryReflectionScene.Stamp stamp = GeometryReflectionScene.BUILD_STAMP.get();
        var pageTicket = GeometryReflectionScene.PAGE_BUILD_TICKET.get();
        GeometryReflectionScene scene = GeometryReflectionScene.global();
        long key = section.getPosition().asLong();
        boolean capturePage = pageTicket != null && pageTicket.submitTime() == time
                && scene.terrainPageTaskCurrent(pageTicket, section, key);
        var boundsTicket = GeometryReflectionScene.PAGE_BOUNDS_TICKET.get();
        if (!capturePage && boundsTicket != null && scene.terrainBoundsTaskCurrent(boundsTicket,
                ((GeometryReflectionAccess.Section)section).metallum$geometryWorld(), key, section, time)) {
            try {
                var positions = new GeometryReflectionMesh.AcceptedBounds();
                for (var pass : List.of(DefaultTerrainRenderPasses.SOLID, DefaultTerrainRenderPasses.CUTOUT)) {
                    var mesh = meshes.get(pass);
                    if (mesh != null) positions.add(mesh.getVertexData().getDirectBuffer());
                }
                this.metallum$boundsReceipt = new GeometryReflectionTerrainPagePublisher.BoundsReceipt(boundsTicket,
                        positions.bounds(SectionPos.x(key), SectionPos.y(key), SectionPos.z(key)));
            } catch (RuntimeException invalidMesh) {
                // An incomplete scan has no authority to narrow the existing guard.
            }
        }
        if (pageTicket != null && !capturePage) {
            this.metallum$pageCapture = GeometryReflectionScene.terrainPageCapture(
                    pageTicket, new float[0][], false, null);
            return;
        }
        if (scene.hasOrdinaryTaskOutputAuthority(stamp)
                && !scene.ordinaryTaskOutputCurrent(stamp, section)) return;
        if (!capturePage && stamp == null && info == BuiltSectionInfo.EMPTY && meshes.isEmpty()) {
            var air = GeometryReflectionScene.EMPTY_AIR_STAMP.get();
            if (air != null && GeometryReflectionScene.global().loadedAirOutputCurrent(air, section)) {
                this.metallum$geometryCandidate = new GeometryReflectionScene.Candidate(air, new float[0][], true, null);
                return;
            }
            var synthetic = GeometryReflectionScene.SYNTHETIC_EMPTY_STAMP.get();
            if (scene.claimSyntheticEmptyOutput(synthetic, section))
                this.metallum$geometryCandidate = new GeometryReflectionScene.Candidate(
                        synthetic, new float[0][], false, null);
            return;
        }
        if (!capturePage && (stamp == null || stamp.key() != key)) return;
        int requested = 0;
        for (TerrainRenderPass pass : new TerrainRenderPass[]{DefaultTerrainRenderPasses.SOLID, DefaultTerrainRenderPasses.CUTOUT}) {
            BuiltSectionMeshParts mesh = meshes.get(pass);
            if (mesh != null) requested += mesh.getVertexData().getLength() / 40;
        }
        GeometryReflectionScene.Lease lease = GeometryReflectionScene.global().reserve(requested);
        if (lease == null) {
            if (capturePage) this.metallum$pageCapture = GeometryReflectionScene.terrainPageCapture(
                    pageTicket, new float[0][], false, null);
            else this.metallum$geometryCandidate = new GeometryReflectionScene.Candidate(stamp, new float[0][], false, null);
            return;
        }
        List<float[]> triangles = new ArrayList<>();
        List<GeometryReflectionMesh.QuadSource> provenance = capturePage ? null : new ArrayList<>();
        boolean valid = true;
        try {
            for (TerrainRenderPass pass : new TerrainRenderPass[]{DefaultTerrainRenderPasses.SOLID, DefaultTerrainRenderPasses.CUTOUT}) {
                BuiltSectionMeshParts mesh = meshes.get(pass);
                if (mesh != null) GeometryReflectionMesh.append(mesh.getVertexData().getDirectBuffer(),
                        SectionPos.x(key) * 16, SectionPos.y(key) * 16, SectionPos.z(key) * 16,
                        triangles, GeometryReflectionBvh.MAX_TRIANGLES, pass == DefaultTerrainRenderPasses.SOLID, provenance);
            }
            GeometryReflectionMesh.associateOverlays(triangles);
        } catch (RuntimeException failure) { valid = false; triangles.clear(); }
        float[][] payload = triangles.toArray(float[][]::new);
        if (capturePage) this.metallum$pageCapture = GeometryReflectionScene.terrainPageCapture(
                pageTicket, payload, valid, lease);
        else this.metallum$geometryCandidate = new GeometryReflectionScene.Candidate(stamp,
                payload, valid, lease, provenance.toArray(GeometryReflectionMesh.QuadSource[]::new));
    }
    @Inject(method = "destroy()V", at = @At("HEAD"))
    private void metallum$discardGeometry(CallbackInfo ci) {
        this.metallum$boundsReceipt = null;
        var page = metallum$terrainPageTake();
        if (page != null) {
            GeometryReflectionScene.global().discardTerrainPageTask(page.ticket());
            page.release();
        }
        if (this.metallum$geometryCandidate != null) {
            GeometryReflectionScene.global().discard(this.metallum$geometryCandidate.stamp());
            GeometryReflectionScene.release(this.metallum$geometryCandidate);
        }
        this.metallum$geometryCandidate = null;
    }
}
