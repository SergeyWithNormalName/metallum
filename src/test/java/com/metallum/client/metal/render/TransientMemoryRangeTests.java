package com.metallum.client.metal.render;

import java.nio.ByteBuffer;

/** Fail-closed range checks shared with the renderer architecture verification target. */
public final class TransientMemoryRangeTests {
    private TransientMemoryRangeTests() {
    }

    public static void run() {
        for (ByteBuffer source : new ByteBuffer[]{ByteBuffer.allocate(80), ByteBuffer.allocateDirect(80)}) {
            for (int i = 0; i < source.capacity(); i++) source.put(i, (byte) (i + 1));
            testTextureUpload(source.duplicate(), 0);
            testTextureUpload(source.asReadOnlyBuffer(), 4);
            testTextureUpload(source.slice(5, 60), 32);
        }
        require(MetalTransientMemory.checkedUploadCopyLength(64L, 16L, 48L) == 48L,
                "exact transient upload range was rejected");
        require(MetalTransientMemory.checkedUploadCopyLength(64L, 64L, 0L) == 0L,
                "empty transient upload at the slice end was rejected");
        expectIllegalState(() -> MetalTransientMemory.checkedUploadCopyLength(64L, 17L, 48L));
        expectIllegalState(() -> MetalTransientMemory.checkedUploadCopyLength(64L, 65L, 0L));
        expectIllegalState(() -> MetalTransientMemory.checkedUploadCopyLength(-1L, 0L, 0L));
        expectIllegalState(() -> MetalTransientMemory.checkedUploadCopyLength(64L, -1L, 1L));
        expectIllegalState(() -> MetalTransientMemory.checkedUploadCopyLength(64L, 0L, -1L));
    }

    private static void testTextureUpload(ByteBuffer source, int start) {
        source.position(start).limit(start + 20);
        ByteBuffer pixels = MetalCommandEncoder.textureUploadSource(source, 16);
        require(pixels.remaining() == 16, "texture upload lost bytes or included trailing data");
        ByteBuffer target = ByteBuffer.allocateDirect(32).position(2).limit(29);
        require(MetalTransientMemory.copyUpload(target, 3L, pixels) == 16, "wrong staged byte count");
        for (int i = 0; i < 16; i++) {
            require(target.get(5 + i) == source.get(start + i), "incorrect staged texel at " + i);
        }
        require(target.get(4) == 0 && target.get(21) == 0, "upload crossed a range boundary");
        require(source.position() == start && source.limit() == start + 20 && pixels.position() == 0
                && target.position() == 2 && target.limit() == 29, "staging mutated a caller's buffer");
        expectIllegalState(() -> MetalTransientMemory.copyUpload(target, 12L, pixels));
        try {
            MetalCommandEncoder.textureUploadSource(source, 21);
            throw new AssertionError("upload read past the logical buffer limit");
        } catch (IllegalArgumentException expected) {
            // Unused backing capacity is not part of the image.
        }
    }

    private static void expectIllegalState(final Runnable action) {
        try {
            action.run();
            throw new AssertionError("Expected IllegalStateException");
        } catch (IllegalStateException expected) {
            // Expected.
        }
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
