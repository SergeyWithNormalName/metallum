package com.metallum.client.compat.vanilla;

import com.metallum.client.gi.semantic.GiSemanticController;
import com.metallum.client.gi.semantic.GiSemanticSectionCandidate;
import com.metallum.client.gi.semantic.GiSemanticSectionTask;
import com.metallum.client.lighting.LightSectionTask;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionScene;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionTerrainPagePublisher;
import org.jspecify.annotations.Nullable;
import com.metallum.client.voxel.VoxelSectionTask;
import com.metallum.client.lighting.AdvancedLightRegistry;
import com.metallum.client.lighting.LightSectionCandidate;
import com.metallum.client.voxel.VoxelClipmapController;
import com.metallum.client.voxel.VoxelSectionCandidate;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;

public record VanillaTerrainSectionData(
        ClientLevel world, long key, @Nullable LightSectionCandidate lights, VoxelSectionCandidate voxels,
        GiSemanticSectionCandidate gi, int receiverFlags, ReflectionUpload reflection
) {
    public record Tickets(
            @Nullable LightSectionTask lights, VoxelSectionTask voxels, GiSemanticSectionTask gi,
            int reflectionSubmit, GeometryReflectionTerrainPagePublisher.@Nullable Ticket reflection
    ) {}

    /** Drops the worker's packed data as soon as the matching raster output is accepted or discarded. */
    public static final class ReflectionUpload {
        private final int submit;
        private final boolean empty;
        private GeometryReflectionTerrainPagePublisher.@Nullable Capture capture;

        public ReflectionUpload(int submit, boolean empty, GeometryReflectionTerrainPagePublisher.@Nullable Capture capture) {
            this.submit = submit;
            this.empty = empty;
            this.capture = capture;
        }

        public GeometryReflectionTerrainPagePublisher.@Nullable BoundsReceipt publish(ClientLevel world, long key, Object owner) {
            var scene = GeometryReflectionScene.global();
            var pending = this.capture;
            this.capture = null;
            return pending != null
                    ? scene.publishTerrainPageCapture(pending, owner, submit)
                    : scene.uncapturedTerrainPage(world, key, owner, empty, submit, null);
        }

        public void discard() {
            var pending = this.capture;
            this.capture = null;
            if (pending != null) {
                GeometryReflectionScene.global().discardTerrainPageTask(pending.ticket());
                pending.release();
            }
        }
    }

    public interface TicketSlot {
        void metallum$setTerrainTickets(Tickets tickets);
    }

    public static final ScopedValue<Tickets> COMPILING = ScopedValue.newInstance();

    public interface RegionLevel {
        ClientLevel metallum$level();
    }

    public interface Slot {
        VanillaTerrainSectionData metallum$takeTerrainData();
        void metallum$setTerrainData(VanillaTerrainSectionData data);
    }

    public static ClientLevel level(final RenderSectionRegion region) {
        return ((RegionLevel) region).metallum$level();
    }

    public void publish(final long currentSection) {
        if (currentSection != key) {
            discard();
            return;
        }
        if (lights != null) {
            var registry = AdvancedLightRegistry.global();
            registry.observeHook(AdvancedLightRegistry.Hook.ACCEPTED_UPLOAD);
            registry.publishAccepted(lights);
        }
        VoxelClipmapController.global().publishAccepted(voxels);
        GiSemanticController.global().publishAccepted(gi);
    }

    public void discard() {
        reflection.discard();
        AdvancedLightRegistry.global().discardCandidate(lights);
        VoxelClipmapController.global().discardCandidate(voxels);
        GiSemanticController.global().discardCandidate(gi);
    }

    public void retire() {
        if (lights != null) AdvancedLightRegistry.global().removeSectionIfOwner(world, key, lights.task().ownerToken());
        if (voxels != null) VoxelClipmapController.global().removeSectionIfOwner(world, key, voxels.task().ownerToken());
        if (gi != null) GiSemanticController.global().removeSectionIfOwner(world, key, gi.task().ownerToken());
    }
}
