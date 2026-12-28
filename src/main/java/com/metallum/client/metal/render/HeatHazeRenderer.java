package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.lighting.LightFrameSnapshot;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.mtl.MTLBlendFactor;
import com.metallum.client.metal.render.mtl.MTLBlendOperation;
import com.metallum.client.metal.render.mtl.MTLColorWriteMask;
import com.metallum.client.metal.render.mtl.MTLPixelFormat;
import com.metallum.client.metal.render.mtl.MTLPrimitiveType;
import com.metallum.client.metal.render.mtl.MTLRenderPipelineDescriptor;
import com.metallum.client.renderer.HeatHazeConfig;
import com.metallum.client.renderer.temporal.FrameState;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.textures.GpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.material.FogType;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;

/** Small depth-tested heat plumes after world translucency, before the hand and UI. */
final class HeatHazeRenderer {
    // One float4 for the copied rectangle, then three per instance. Offsets are 256-byte aligned.
    private static final int STRIDE = (16 + HeatHazeSources.CAPACITY * 48 + 255) & ~255;
    private final HeatHazeSources sources = new HeatHazeSources();
    private final Matrix4f projection = new Matrix4f(), view = new Matrix4f();
    private final float[] elements = new float[16];
    private final Vector4f bottom = new Vector4f(), top = new Vector4f();
    private @Nullable LightFrameSnapshot lights;
    private @Nullable MetalGpuBuffer ring;
    private @Nullable MetalGpuTexture snapshot;
    private MemorySegment pipeline = MemorySegment.NULL;
    private MTLPixelFormat pipelineFormat = MTLPixelFormat.Invalid;
    private long prepared = -1L, consumed = -1L;
    private int left, right, firstRow, lastRow;
    private boolean failed;

    void prepare(long submit, @Nullable LightFrameSnapshot inputs) {
        prepared = submit;
        lights = !failed && inputs != null && inputs.staticLightCount() > 0 && HeatHazeConfig.enabled()
                ? inputs : null;
        if (lights == null) sources.invalidate();
    }

    void render(MetalDevice device, MetalGpuTexture scene, MetalGpuTexture depth, @Nullable FrameState frame) {
        var inputs = lights;
        if (inputs == null || failed || frame == null || prepared == consumed
                || prepared != frame.submitIndex() || prepared != device.commandEncoder.currentSubmitIndex()
                || !HeatHazeConfig.enabled()) return;
        consumed = prepared;
        lights = null;
        int width = scene.getWidth(0), height = scene.getHeight(0);
        if (width != frame.renderExtent().width() || height != frame.renderExtent().height()
                || width != depth.getWidth(0) || height != depth.getHeight(0)) return;
        var client = Minecraft.getInstance();
        var level = client.level;
        if (level == null || client.gameRenderer.mainCamera().getFluidInCamera() != FogType.NONE) return;
        try {
            sources.collect(level, frame, inputs);
            if (sources.count() == 0) return;
            if (ring == null) {
                ring = new MetalGpuBuffer(device, GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                        (long) STRIDE * MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT);
            }
            int offset = frame.inFlightSlot() * STRIDE;
            var packet = ring.sliceStorage(offset, STRIDE);
            float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(false);
            float time = ((level.getGameTime() % 1280) + partial) / 1280f;
            int count = project(packet, frame, width, height, time);
            if (count == 0) return;
            if (pipelineFormat != scene.mtlPixelFormat()) {
                var next = createPipeline(device, scene.mtlPixelFormat());
                if (!MetalNativeBridge.isNullHandle(pipeline)) device.queueResourceRelease(pipeline);
                pipeline = next;
                pipelineFormat = scene.mtlPixelFormat();
            }
            int w = right - left, h = lastRow - firstRow;
            // Only copy the visible bounds, including the bilinear filter's guard pixels.
            // A single GPU-only texture is ordered by the device's graphics queue.
            if (snapshot == null || snapshot.getFormat() != scene.getFormat()
                    || w > snapshot.getWidth(0) || h > snapshot.getHeight(0)) {
                int allocW = Math.max(snapshot == null ? 0 : snapshot.getWidth(0), (w + 255) & ~255);
                int allocH = Math.max(snapshot == null ? 0 : snapshot.getHeight(0), (h + 255) & ~255);
                if (snapshot != null) snapshot.close();
                snapshot = new MetalGpuTexture(device, GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                        "MacLuma heat haze", scene.getFormat(), allocW, allocH, 1, 1);
            }
            var commands = device.commandEncoder;
            commands.prepareTextureForRead(depth);
            commands.copyTextureToTexture(scene, snapshot, 0, 0, 0, left, firstRow, w, h);
            commands.prepareTextureForRead(snapshot);
            commands.endEncoder();
            var encoder = commands.commandBuffer().makeRenderCommandEncoder(
                    scene.nativeHandle(), null, null, width, height,
                    0, 0f, 0f, 0f, 0f, 0, 0, 1.0, MetalGpuTimingStage.NONE.nativeId());
            try {
                commands.waitForExternalRenderEncoder(encoder);
                encoder.setRenderPipelineState(pipeline);
                encoder.setBuffer(ring.nativeHandle(), offset, 0, MetalCompiledRenderPipeline.STAGE_ALL);
                encoder.setTexture(snapshot.nativeHandle(), 0, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                encoder.setTexture(depth.nativeHandle(), 1, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
                encoder.drawPrimitives(MTLPrimitiveType.Triangle, 0, 6, count, 0);
            } finally {
                commands.endExternalRenderEncoder(encoder);
            }
        } catch (RuntimeException e) {
            failed = true;
            device.commandEncoder.endEncoder();
            Metallum.LOGGER.warn("Heat haze unavailable for this device", e);
        }
    }

    private int project(ByteBuffer packet, FrameState frame, int width, int height, float time) {
        float strength = HeatHazeConfig.strength();
        var transforms = frame.currentTransforms();
        for (int n = 0; n < 16; n++) elements[n] = (float) transforms.view().element(n);
        view.set(elements);
        for (int n = 0; n < 16; n++) elements[n] = (float) transforms.projection().element(n);
        projection.set(elements);
        if (!view.isFinite() || !projection.isFinite()) return 0;
        var camera = frame.currentCameraPosition();
        left = width;
        firstRow = height;
        right = lastRow = 0;
        packet.clear().position(16);
        int count = 0;
        for (int i = 0; i < sources.count(); i++) {
            float dx = (float) (sources.x(i) + 0.5 - camera.x());
            float dy = (float) (sources.y(i) - camera.y());
            float dz = (float) (sources.z(i) + 0.5 - camera.z());
            boolean lava = sources.kind(i) == HeatHazeSources.LAVA;
            float foot = lava ? 0.92f : sources.kind(i) == HeatHazeSources.CAMPFIRE ? 0.52f : 0.65f;
            float distance2 = dx * dx + dz * dz + (dy + foot) * (dy + foot);
            float fade = distanceFade(distance2, lava);
            if (fade <= 0f) continue;
            float radius = lava ? 0.70f : 0.57f;
            if (!endpoint(bottom, dx, dy + foot, dz, radius)
                    || !endpoint(top, dx, dy + foot + (lava ? 0.98f : 1.52f), dz, radius)) continue;
            float x0 = Math.min(bottom.x - bottom.w, top.x - top.w);
            float x1 = Math.max(bottom.x + bottom.w, top.x + top.w);
            float y0 = Math.min(bottom.y, top.y), y1 = Math.max(bottom.y, top.y);
            if (x0 >= 1 || x1 <= -1 || y0 >= 1 || y1 <= -1 || y1 - y0 < 0.003f) continue;
            left = Math.min(left, (int) ((x0 + 1f) * width * 0.5f) - 6);
            right = Math.max(right, (int) ((x1 + 1f) * width * 0.5f) + 7);
            firstRow = Math.min(firstRow, (int) ((y0 + 1f) * height * 0.5f) - 6);
            lastRow = Math.max(lastRow, (int) ((y1 + 1f) * height * 0.5f) + 7);
            int seed = sources.x(i) * 73856093 ^ sources.z(i) * 19349663 ^ sources.y(i) * 83492791;
            bottom.get(packet.position(), packet);
            top.get(packet.position() + 16, packet);
            packet.position(packet.position() + 32);
            packet.putFloat(time).putFloat((seed & 1023) / 1024f)
                    .putFloat(Math.min(3.2f, height * (lava ? 0.00105f : 0.00165f)))
                    .putFloat(strength * fade * (lava ? 0.55f : 0.83f));
            count++;
        }
        left = Math.max(0, left);
        firstRow = Math.max(0, firstRow);
        right = Math.min(width, right);
        lastRow = Math.min(height, lastRow);
        packet.putFloat(0, left).putFloat(4, firstRow).putFloat(8, right).putFloat(12, lastRow);
        return count;
    }

    private boolean endpoint(Vector4f dst, float x, float y, float z, float radius) {
        view.transform(dst.set(x, y, z, 0f));
        dst.w = 1.0f;
        projection.transform(dst);
        if (dst.w < 0.25f || !dst.isFinite()) return false;
        dst.set(dst.x / dst.w, dst.y / dst.w, dst.z / dst.w, Math.abs(projection.m00()) * radius / dst.w);
        return true;
    }

    static float distanceFade(float distanceSquared, boolean lava) {
        float near = Math.clamp((distanceSquared - 0.36f) / 1.1f, 0f, 1f);
        // A flat lake fits the 128-source budget within six blocks. Fade
        // before a moving camera can expose the nearest-source cutoff.
        float far = lava ? (36f - distanceSquared) / 27f : (196f - distanceSquared) / 160f;
        far = Math.clamp(far, 0f, 1f);
        return near * far * far * (3f - 2f * far);
    }

    private static MemorySegment createPipeline(MetalDevice device, MTLPixelFormat format) {
        var vertex = device.getOrCompileFunction("", "metallum_heat_haze_vs");
        var fragment = device.getOrCompileFunction("", "metallum_heat_haze_fs");
        if (MetalNativeBridge.isNullHandle(vertex) || MetalNativeBridge.isNullHandle(fragment)) {
            throw new IllegalStateException("Missing heat haze shaders");
        }
        try (var desc = new MTLRenderPipelineDescriptor()) {
            desc.setCompiledFunctions(vertex, fragment);
            desc.setAttachmentFormats(format, MTLPixelFormat.Invalid,
                    MTLPixelFormat.Invalid, MTLPixelFormat.Invalid);
            desc.setBlendState(0, MTLBlendFactor.SourceAlpha, MTLBlendFactor.OneMinusSourceAlpha,
                    MTLBlendOperation.Add, MTLBlendFactor.Zero, MTLBlendFactor.One,
                    MTLBlendOperation.Add, MTLColorWriteMask.All.value);
            var handle = MetalNativeBridge.metallum_MTLDevice_makeRenderPipelineState(
                    device.metalDeviceHandle(), desc.handle());
            if (MetalNativeBridge.isNullHandle(handle)) throw new IllegalStateException("Heat haze pipeline failed");
            return handle;
        }
    }

    void close(MetalDevice device) {
        if (ring != null) ring.close();
        if (snapshot != null) snapshot.close();
        if (!MetalNativeBridge.isNullHandle(pipeline)) device.queueResourceRelease(pipeline);
        pipeline = MemorySegment.NULL;
        lights = null;
    }
}
