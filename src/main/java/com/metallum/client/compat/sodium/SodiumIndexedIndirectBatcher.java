package com.metallum.client.compat.sodium;

import com.metallum.client.metal.render.MetalCommandEncoder;
import com.metallum.client.metal.render.MetalDevice;
import com.metallum.client.compat.sodium.SodiumIndexedIndirectBatchAccess;
import com.metallum.client.compat.sodium.SodiumZeroSkyRegionAccess;
import com.metallum.client.compat.sodium.SodiumLightSidecar;
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataUnsafe;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.util.iterator.ByteIterator;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.MultiDrawBatch;
import net.caffeinemc.mods.sodium.client.gpu.device.context.DrawContext;
import net.caffeinemc.mods.sodium.client.render.chunk.data.SectionRenderDataStorage;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkDrawIndexedIndirectCommand;

import java.util.Iterator;

/**
 * Uploads finalized Sodium indirect batches before terrain rendering begins.
 *
 * <p>Sodium deliberately fills every per-region batch in a first loop and draws the same
 * batches in a second loop. Snapshotting in that gap keeps the AGX lifetime fix intact while
 * allowing private uploads to share one blit encoder. For a joined CUTOUT layer the backend
 * can instead fill its own mapped snapshots without interrupting SOLID. Both paths consume
 * immutable ranges protected by the current submit's semaphore.</p>
 */
public final class SodiumIndexedIndirectBatcher {
    private static long nextRenderInvocationEpoch = 1L;
    private static long activeRenderInvocationEpoch = Long.MIN_VALUE;

    private SodiumIndexedIndirectBatcher() {
    }

    public static void prepare(
            final ChunkRenderListIterable renderLists,
            final TerrainRenderPass pass
    ) {
        MetalDevice device = MetalDevice.getInstance();
        if (device == null) {
            activeRenderInvocationEpoch = Long.MIN_VALUE;
            return;
        }
        MetalCommandEncoder encoder = device.createCommandEncoder();
        long submitIndex = device.currentSubmitIndex();
        long renderInvocationEpoch = nextRenderInvocationEpoch++;
        if (renderInvocationEpoch == Long.MIN_VALUE) {
            renderInvocationEpoch = nextRenderInvocationEpoch++;
        }
        activeRenderInvocationEpoch = renderInvocationEpoch;
        encoder.prepareSodiumTerrainLayer(pass == DefaultTerrainRenderPasses.SOLID,
                pass == DefaultTerrainRenderPasses.CUTOUT);

        Iterator<ChunkRenderList> iterator = renderLists.iterator(pass.isTranslucent());
        while (iterator.hasNext()) {
            ChunkRenderList renderList = iterator.next();
            RenderRegion region = renderList.getRegion();
            SectionRenderDataStorage storage = region.getStorage(pass);
            if (storage == null || region.getResources() == null) {
                continue;
            }
            MultiDrawBatch batch = region.getCachedBatch(pass);
            if (batch.isEmpty() || !(batch instanceof SodiumIndexedIndirectBatchAccess access)) {
                continue;
            }

            long byteLength = Math.multiplyExact(
                    (long) batch.size,
                    VkDrawIndexedIndirectCommand.SIZEOF
            );
            if (access.metallum$commandAddress() == MemoryUtil.NULL || byteLength > Integer.MAX_VALUE) {
                continue;
            }
            long drawnG5CarrierSlices = access.metallum$getDrawnG5CarrierSlices();
            GpuBufferSlice snapshot = encoder.snapshotSodiumIndexedIndirectCommands(
                    access.metallum$commandAddress(), Math.toIntExact(byteLength));
            access.metallum$setPreparedSnapshot(submitIndex,renderInvocationEpoch,drawnG5CarrierSlices,snapshot);
            access.metallum$setPreparedZeroSky(provenZeroSky(renderList, storage, pass));
            access.metallum$setPreparedWaterOnly(provenWaterOnly(renderList, storage, pass));
        }
    }

    private static boolean provenZeroSky(ChunkRenderList list, SectionRenderDataStorage storage,
            TerrainRenderPass pass) {
        if (SodiumLightSidecar.isRuntimeActive()) return false;
        int passIndex = -1;
        TerrainRenderPass[] passes = DefaultTerrainRenderPasses.ALL;
        for (int i = 0; i < passes.length; i++) if (passes[i] == pass) { passIndex = i; break; }
        if (passIndex < 0 || passIndex >= Integer.SIZE) return false;
        int bit = 1 << passIndex;
        SodiumZeroSkyRegionAccess region = (SodiumZeroSkyRegionAccess) list.getRegion();
        ByteIterator sections = list.sectionsWithGeometryIterator(pass.isTranslucent());
        if (sections == null) return false;
        boolean any = false;
        while (sections.hasNext()) {
            int section = sections.nextByteAsInt();
            if (SectionRenderDataUnsafe.getSliceMask(storage.getDataPointer(section)) == 0) continue;
            any = true;
            if ((region.metallum$getZeroSkyPassMask(section) & bit) == 0) return false;
        }
        return any;
    }

    // Sodium's sorted and shared-index paths both start with this section
    // iterator and intersect the slice mask with visible faces. Include even
    // culled faces so the proof never depends on the order of the index buffer.
    private static boolean provenWaterOnly(ChunkRenderList list, SectionRenderDataStorage storage,
            TerrainRenderPass pass) {
        if (pass != DefaultTerrainRenderPasses.TRANSLUCENT) return false;
        SodiumZeroSkyRegionAccess region = (SodiumZeroSkyRegionAccess) list.getRegion();
        ByteIterator sections = list.sectionsWithGeometryIterator(true);
        if (sections == null) return false;
        boolean any = false;
        while (sections.hasNext()) {
            int section = sections.nextByteAsInt();
            if (SectionRenderDataUnsafe.getSliceMask(storage.getDataPointer(section)) == 0) continue;
            if (!SodiumWaterCensus.isWaterOnly(region.metallum$reflectionReceivers(section))) return false;
            any = true;
        }
        return any;
    }

    public static boolean drawPrepared(
            final MultiDrawBatch batch,
            final DrawContext context
    ) {
        if (!(context instanceof MetalDrawContext metalContext)
                || !(batch instanceof SodiumIndexedIndirectBatchAccess access)) {
            return false;
        }
        MetalDevice device = MetalDevice.getInstance();
        if (device == null) {
            return false;
        }

        long requiredBytes = Math.multiplyExact(
                (long) batch.size,
                VkDrawIndexedIndirectCommand.SIZEOF
        );
        long submitIndex = device.currentSubmitIndex();
        long renderInvocationEpoch = activeRenderInvocationEpoch;
        long drawnG5CarrierSlices = access.metallum$getPreparedDrawnG5CarrierSlices(
                submitIndex,
                renderInvocationEpoch
        );
        boolean zeroSky = access.metallum$getPreparedZeroSky(submitIndex, renderInvocationEpoch)
                && !SodiumLightSidecar.isRuntimeActive();
        boolean waterOnly = !zeroSky && access.metallum$isPreparedWaterOnly(submitIndex, renderInvocationEpoch);
        GpuBufferSlice snapshot = access.metallum$takePreparedSnapshot(
                submitIndex,
                renderInvocationEpoch
        );
        if (snapshot == null || !preparedSnapshotMatches(
                submitIndex,
                submitIndex,
                renderInvocationEpoch,
                renderInvocationEpoch,
                snapshot.length(),
                requiredBytes
        ) || drawnG5CarrierSlices < 0L) {
            return false;
        }
        metalContext.drawPreparedIndexedIndirect(snapshot, batch.size, drawnG5CarrierSlices, zeroSky, waterOnly);
        return true;
    }

    public static boolean preparedSnapshotMatches(
            final long preparedSubmitIndex,
            final long currentSubmitIndex,
            final long preparedRenderInvocationEpoch,
            final long currentRenderInvocationEpoch,
            final long preparedBytes,
            final long requiredBytes
    ) {
        return preparedSubmitIndex == currentSubmitIndex
                && preparedRenderInvocationEpoch == currentRenderInvocationEpoch
                && currentRenderInvocationEpoch != Long.MIN_VALUE
                && requiredBytes > 0L
                && preparedBytes >= requiredBytes;
    }
}
