package com.metallum.client.compat.sodium;

import com.metallum.client.lighting.reflection.geometry.GeometryReflectionModelCapture.CaptureFactory;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionModelCapture.CapturingConsumer;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionModelCapture.NodeCapture;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter;
import org.lwjgl.system.MemoryStack;

public final class SodiumReflectionVertexCapture implements CaptureFactory {
    @Override
    public CapturingConsumer create(final VertexConsumer delegate, final NodeCapture capture) {
        return new SodiumCapturingConsumer(delegate, capture);
    }

    public static final class SodiumCapturingConsumer extends CapturingConsumer implements VertexBufferWriter {
        public SodiumCapturingConsumer(final VertexConsumer delegate, final NodeCapture capture) {
            super(delegate, capture);
        }

        @Override
        public boolean canUseIntrinsics() {
            VertexConsumer delegate = forwardingDelegate();
            return delegate == null || VertexBufferWriter.tryOf(delegate) != null;
        }

        @Override
        public void push(final MemoryStack stack, final long pointer, final int count, final VertexFormat format) {
            capturePackedVertices(pointer, count, format);
            VertexConsumer delegate = forwardingDelegate();
            if (delegate != null) {
                VertexBufferWriter.of(delegate).push(stack, pointer, count, format);
            }
        }
    }
}
