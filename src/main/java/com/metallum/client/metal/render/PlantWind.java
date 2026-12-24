package com.metallum.client.metal.render;

import com.metallum.client.metal.render.mtl.MTLRenderCommandEncoder;
import com.metallum.client.renderer.style.VisualStyleRuntime;
import com.metallum.client.renderer.temporal.FrameStatePacketRing;
import net.minecraft.client.Minecraft;

import java.nio.ByteBuffer;

/** One float4 per submission, shared by the cutout and sun shadow vertex stages. */
final class PlantWind implements AutoCloseable {
    private static final int STRIDE = 16;
    static final int BYTES = STRIDE * FrameStatePacketRing.SLOT_COUNT;
    private final MetalGpuBuffer buffer;
    private final ByteBuffer data;
    private long written = Long.MIN_VALUE;

    PlantWind(MetalGpuBuffer buffer) {
        this.buffer = buffer;
        data = buffer.currentStorage();
    }

    void bind(MTLRenderCommandEncoder encoder, long submit) {
        int offset = (int) (submit % FrameStatePacketRing.SLOT_COUNT) * STRIDE;
        if (written != submit) {
            Minecraft client = Minecraft.getInstance();
            var level = client.level;
            var camera = client.gameRenderer.mainCamera().position();
            float partial = client.getDeltaTracker().getGameTimeDeltaPartialTick(false);
            // Integer wave numbers in the shader wrap every 256 blocks and 64 seconds.
            data.putFloat(offset, (float) (camera.x % 256.0));
            data.putFloat(offset + 4, (float) (camera.z % 256.0));
            data.putFloat(offset + 8, level == null ? 0 : ((level.getGameTime() % 1280) + partial) / 1280f);
            data.putFloat(offset + 12, level == null ? 0 : VisualStyleRuntime.activeResolvedProfile().plantSwayStrength()
                    * (1.0f + 0.35f * level.getRainLevel(partial)));
            written = submit;
        }
        encoder.setBuffer(buffer.nativeHandle(), offset, 23, MetalCompiledRenderPipeline.STAGE_VERTEX);
    }

    @Override
    public void close() {
        buffer.close();
    }
}
