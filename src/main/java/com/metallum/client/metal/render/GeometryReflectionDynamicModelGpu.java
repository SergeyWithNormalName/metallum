package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionDynamicModels;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionBvh;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionEntityTextureArray;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionModelCapture;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.textures.GpuTexture;
import java.lang.foreign.MemorySegment;
import java.util.List;

/** Publishes model BVHs and texture arrays for both reflection paths using submit-pinned slots. */
final class GeometryReflectionDynamicModelGpu implements AutoCloseable {
    private final MetalDevice device;
    private final GeometryReflectionBvh.ModelScratch scratch = new GeometryReflectionBvh.ModelScratch();
    private final GeometryReflectionGuardSlotPool modelSlots =
            new GeometryReflectionGuardSlotPool(MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT + 1);
    private final MemorySegment[] modelBuffers = new MemorySegment[modelSlots.slotCount()];
    private final MemorySegment[] modelContents = new MemorySegment[modelSlots.slotCount()];
    private final GeometryReflectionGuardSlotPool modelArraySlots =
            new GeometryReflectionGuardSlotPool(MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT + 1);
    private final MetalGpuTexture[] modelArrayTextures = new MetalGpuTexture[modelArraySlots.slotCount()];
    private int currentModel = -1;
    private int currentModelArray = -1;
    private Object preparedModelWorld;
    private long preparedModelRevision = -1;
    private int preparedModelOriginX, preparedModelOriginY, preparedModelOriginZ;
    private long preparedModelResourceGeneration = -1;
    private List<GeometryReflectionEntityTextureArray.Material> currentModelArrayMaterials = List.of();
    private MetalGpuSampler currentModelArraySampler;
    private int currentModelArrayMask;
    private int currentModelLayerMask;
    private long preparedModelSubmit = -1;
    private boolean preparedModelMaterialsIncomplete;

    GeometryReflectionDynamicModelGpu(MetalDevice device) {
        this.device = device;
        try {
            long modelCapacity = GeometryReflectionDynamicModels.MAX_FLOATS * (long) Float.BYTES;
            for (int slot = 0; slot < modelBuffers.length; slot++) {
                modelBuffers[slot] = allocate(modelCapacity);
                modelContents[slot] = MetalNativeBridge.metallum_get_buffer_contents(modelBuffers[slot])
                        .reinterpret(modelCapacity);
            }
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }

    private MemorySegment allocate(long bytes) {
        MemorySegment buffer = MetalNativeBridge.metallum_create_buffer(device.metalDeviceHandle(), bytes, 0L);
        if (MetalNativeBridge.isNullHandle(buffer)) {
            throw new IllegalStateException("model reflection buffer allocation failed");
        }
        return buffer;
    }

    record ResolvedArraySource(GeometryReflectionEntityTextureArray.Material descriptor,
            MetalGpuTexture texture, MetalGpuSampler sampler) { }

    boolean ready() { return currentModel >= 0; }

    long revision() { return preparedModelRevision; }

    int layerMask() { return currentModelLayerMask; }

    MetalGpuTexture texture() {
        return currentModelLayerMask == 0 ? null : modelArrayTextures[currentModelArray];
    }

    MetalGpuSampler sampler() {
        return currentModelLayerMask == 0 ? null : currentModelArraySampler;
    }

    MemorySegment pin(long submit) {
        modelSlots.noteUse(currentModel, submit);
        if (currentModelLayerMask != 0) modelArraySlots.noteUse(currentModelArray, submit);
        return modelBuffers[currentModel];
    }

    boolean matches(GeometryReflectionModelCapture.Snapshot source, int originX, int originY, int originZ) {
        return preparedModelWorld == source.worldIdentity() && preparedModelRevision == source.revision()
                && preparedModelResourceGeneration == GeometryReflectionModelCapture.resourceGeneration()
                && preparedModelOriginX == originX && preparedModelOriginY == originY
                && preparedModelOriginZ == originZ
                && (currentModelLayerMask == 0 || availableModelArrayMask() != 0);
    }

    void prepare(MetalCommandEncoder commands, GeometryReflectionModelCapture.Snapshot source,
            int originX, int originY, int originZ) {
        long submit = commands.currentSubmitIndex();
        if (matches(source, originX, originY, originZ)
                && (!preparedModelMaterialsIncomplete || preparedModelSubmit == submit)) return;
        modelSlots.advanceCompleted(commands.completedSubmitIndex());
        int free = modelSlots.findWritableSlot(currentModel);
        if (free < 0) return;
        var wanted = GeometryReflectionDynamicModels.materials(source);
        ensureDynamicModelArray(wanted, commands);
        int available = availableModelArrayMask();
        var resident = available == 0 ? List.<GeometryReflectionEntityTextureArray.Material>of() : currentModelArrayMaterials;
        int layerMask = residentModelArraySlices(wanted, resident, available);
        var packet = GeometryReflectionDynamicModels.buildForUpload(source,
                originX * 16, originY * 16, originZ * 16, resident, layerMask, scratch);
        boolean incomplete = Integer.bitCount(layerMask) != wanted.size();
        if (packet == null) {
            publish(source, originX, originY, originZ, -1, 0);
            preparedModelSubmit = submit;
            preparedModelMaterialsIncomplete = incomplete;
            return;
        }
        MetalGpuTexture array = layerMask == 0 ? null : modelArrayTextures[currentModelArray];
        GeometryReflectionDynamicModels.writeLayerMetadata(packet, layerMask,
                array == null ? 0 : array.getWidth(0), array == null ? 0 : array.getHeight(0));
        MemorySegment.copy(packet.packed(), 0, modelContents[free], java.lang.foreign.ValueLayout.JAVA_FLOAT,
                0, scratch.usedFloats());
        modelSlots.publish(free);
        publish(source, originX, originY, originZ, free, layerMask);
        preparedModelSubmit = submit;
        preparedModelMaterialsIncomplete = incomplete;
    }

    private void publish(GeometryReflectionModelCapture.Snapshot source, int originX, int originY, int originZ,
            int slot, int layerMask) {
        if (currentModel >= 0) modelSlots.retire(currentModel);
        currentModel = slot;
        currentModelLayerMask = layerMask;
        preparedModelWorld = source.worldIdentity();
        preparedModelRevision = source.revision();
        preparedModelResourceGeneration = GeometryReflectionModelCapture.resourceGeneration();
        preparedModelOriginX = originX;
        preparedModelOriginY = originY;
        preparedModelOriginZ = originZ;
    }

    void disable(GeometryReflectionModelCapture.Snapshot source, int originX, int originY, int originZ) {
        publish(source, originX, originY, originZ, -1, 0);
        preparedModelMaterialsIncomplete = false;
    }

    private int availableModelArrayMask() {
        return currentModelArray >= 0 && modelArrayTextures[currentModelArray] != null
                && !modelArrayTextures[currentModelArray].isClosed()
                && currentModelArraySampler != null && !currentModelArraySampler.isClosed() ? currentModelArrayMask : 0;
    }

    /** The packed triangle layer and extent index must address the current native array, not the request order. */
    static int residentModelArraySlices(List<GeometryReflectionEntityTextureArray.Material> wanted,
            List<GeometryReflectionEntityTextureArray.Material> resident, int residentMask) {
        int slices = 0;
        for (var desired : wanted) {
            int slice = copiedModelLayer(desired, resident, residentMask);
            if (slice >= 0) slices |= 1 << slice;
        }
        return slices;
    }

    static int copiedModelLayer(GeometryReflectionEntityTextureArray.Material wanted,
            List<GeometryReflectionEntityTextureArray.Material> copied, int copiedMask) {
        for (int layer = 0; layer < copied.size(); layer++) {
            if ((copiedMask & (1 << layer)) != 0
                    && GeometryReflectionEntityTextureArray.sameMaterial(wanted, copied.get(layer))) return layer;
        }
        return -1;
    }

    private void ensureDynamicModelArray(List<GeometryReflectionEntityTextureArray.Material> wanted,
            MetalCommandEncoder commands) {
        if (wanted.isEmpty()) return;
        int availableCopies = availableModelArrayMask();
        if (Integer.bitCount(residentModelArraySlices(wanted, currentModelArrayMaterials, availableCopies)) == wanted.size())
            return; // Reordering or removing owners needs no replacement array.
        modelArraySlots.advanceCompleted(commands.completedSubmitIndex());
        int free = modelArraySlots.findWritableSlot(currentModelArray);
        if (free < 0) return;
        var sources = new ResolvedArraySource[wanted.size()];
        int[] copiedLayers = new int[wanted.size()];
        ResolvedArraySource first = null;
        int previousLayers = 0, usableLayers = 0;
        var arrayShape = wanted.getFirst();
        int width = arrayShape.width(), height = arrayShape.height(), mips = arrayShape.mipLevels();
        for (int layer = 0; layer < sources.length; layer++) {
            copiedLayers[layer] = -1;
            var descriptor = wanted.get(layer);
            if (!GeometryReflectionEntityTextureArray.compatibleDynamicArray(arrayShape, descriptor)) continue;
            width = Math.max(width, descriptor.width());
            height = Math.max(height, descriptor.height());
            int copiedLayer = copiedModelLayer(descriptor, currentModelArrayMaterials, availableCopies);
            if (copiedLayer >= 0) {
                copiedLayers[layer] = copiedLayer;
                previousLayers |= 1 << layer;
                usableLayers |= 1 << layer;
                continue;
            }
            sources[layer] = resolveArraySource(device, descriptor);
            if (sources[layer] == null) continue;
            if (first == null) first = sources[layer];
            usableLayers |= 1 << layer;
        }
        if (usableLayers == previousLayers) return;
        int slices = GeometryReflectionEntityTextureArray.dynamicArraySlices(wanted.size());
        if (GeometryReflectionEntityTextureArray.dynamicArrayBytes(width, height, slices, mips)
                > GeometryReflectionEntityTextureArray.MAX_DYNAMIC_ARRAY_SLOT_BYTES) return;

        modelArraySlots.publish(free);
        long submit = commands.currentSubmitIndex();
        modelArraySlots.noteUse(free, submit); // The staged array is itself a blit destination.
        try {
            MetalGpuTexture destination = modelArrayTextures[free];
            if (destination == null || destination.isClosed()
                    || !sameTextureShape(destination, width, height, mips) || destination.getDepthOrLayers() < slices) {
                MetalGpuTexture replacement = (MetalGpuTexture) device.createTexture("Metallum dynamic model reflection textures",
                        GpuTexture.USAGE_COPY_SRC | GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                        GpuFormat.RGBA8_UNORM, width, height,
                        slices, mips);
                if (destination != null && !destination.isClosed()) destination.close();
                modelArrayTextures[free] = destination = replacement;
            }
            for (int layer = 0; layer < sources.length; layer++) {
                int layerBit = 1 << layer;
                if ((usableLayers & layerBit) == 0) continue;
                int copiedLayer = copiedLayers[layer];
                boolean alreadyCopied = copiedLayer >= 0;
                if (alreadyCopied) modelArraySlots.noteUse(currentModelArray, submit);
                MetalGpuTexture texture = alreadyCopied ? modelArrayTextures[currentModelArray] : sources[layer].texture();
                int sourceSlice = alreadyCopied ? copiedLayer : 0;
                try {
                    var material = wanted.get(layer);
                    if (GeometryReflectionEntityTextureArray.supportsPaddedCopy(material)) {
                        commands.copyTextureToTextureSlice(texture, destination, 0, sourceSlice, layer,
                                material.width(), material.height());
                    } else {
                        for (int mip = 0; mip < mips; mip++) {
                            commands.copyTextureToTextureSlice(texture, destination, mip, sourceSlice, layer);
                        }
                    }
                } catch (RuntimeException layerFailure) {
                    usableLayers &= ~layerBit;
                    Metallum.LOGGER.debug("Could not copy dynamic model reflection texture layer {}", layer, layerFailure);
                }
            }
        } catch (RuntimeException uploadFailure) {
            modelArraySlots.retire(free);
            Metallum.LOGGER.debug("Could not stage dynamic model reflection textures", uploadFailure);
            return;
        }
        if ((usableLayers & previousLayers) != previousLayers || usableLayers == 0) {
            modelArraySlots.retire(free);
            return;
        }
        if (currentModelArray >= 0) modelArraySlots.retire(currentModelArray);
        currentModelArray = free;
        currentModelArrayMaterials = wanted;
        currentModelArrayMask = usableLayers;
        if (first != null) currentModelArraySampler = first.sampler();
    }

    private static boolean sameTextureShape(MetalGpuTexture target, int width, int height, int mips) {
        return target.getWidth(0) == width && target.getHeight(0) == height && target.getMipLevels() == mips;
    }

    static ResolvedArraySource resolveArraySource(MetalDevice device,
            GeometryReflectionEntityTextureArray.Material descriptor) {
        try {
            var identifier = net.minecraft.resources.Identifier.parse(descriptor.textureId());
            var texture = net.minecraft.client.Minecraft.getInstance().getTextureManager().getTexture(identifier);
            GpuTexture gpuTexture = texture.getTexture();
            if (!(gpuTexture instanceof MetalGpuTexture metalTexture) || metalTexture.isClosed()
                    || !metalTexture.belongsTo(device) || metalTexture != descriptor.textureIdentity()
                    || metalTexture.getFormat() != GpuFormat.RGBA8_UNORM
                    || metalTexture.getDepthOrLayers() != 1
                    || metalTexture.getWidth(0) != descriptor.width()
                    || metalTexture.getHeight(0) != descriptor.height()
                    || metalTexture.getMipLevels() != descriptor.mipLevels()
                    || descriptor.resourceGeneration() != GeometryReflectionModelCapture.resourceGeneration()
                    || !(texture.getSampler() instanceof MetalGpuSampler sampler) || sampler.isClosed()
                    || !sampler.belongsTo(device)
                    || !descriptor.samplerKey().equals(MetalDevice.geometryReflectionSamplerKey(sampler))) {
                return null;
            }
            return new ResolvedArraySource(descriptor, metalTexture, sampler);
        } catch (RuntimeException staleOrUnavailable) {
            return null;
        }
    }

    @Override public void close() {
        for (MetalGpuTexture texture : modelArrayTextures) {
            if (texture != null && !texture.isClosed()) texture.close();
        }
        for (MemorySegment buffer : modelBuffers) {
            if (buffer != null && !MetalNativeBridge.isNullHandle(buffer)) device.queueResourceRelease(buffer);
        }
    }
}
