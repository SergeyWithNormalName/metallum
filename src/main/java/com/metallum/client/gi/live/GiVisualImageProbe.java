package com.metallum.client.gi.live;

import com.google.gson.GsonBuilder;
import com.metallum.Metallum;
import com.metallum.client.metal.render.MetalCommandEncoder;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** One reusable, explicitly isolated asynchronous raw HDR crop, usable in GI ON and OFF arms. */
public final class GiVisualImageProbe implements AutoCloseable {
    public static final int MAX_EDGE = 128;
    public static final int PIXEL_CAPACITY_BYTES = MAX_EDGE * MAX_EDGE * 8;
    /** Native completion status lives after the maximum pixel payload, with bounded alignment. */
    public static final int STAGING_BYTES = PIXEL_CAPACITY_BYTES + 256;

    public record CaptureIdentity(
            String label, long renderedFrame,
            double cameraX, double cameraY, double cameraZ,
            float cameraYaw, float cameraPitch, int sourceEncoding,
            Map<String, Object> fieldIdentity
    ) {
        public CaptureIdentity {
            if (label == null || !label.matches("[A-Za-z0-9_-]{1,96}") || renderedFrame < 0
                    || !Double.isFinite(cameraX) || !Double.isFinite(cameraY)
                    || !Double.isFinite(cameraZ) || !Float.isFinite(cameraYaw)
                    || !Float.isFinite(cameraPitch) || sourceEncoding < 0 || sourceEncoding > 2) {
                throw new IllegalArgumentException("Invalid rendered GI image identity");
            }
            fieldIdentity = Map.copyOf(fieldIdentity);
        }
    }

    private final Path directory;
    private final GpuBuffer buffer;
    private final Runnable completion = this::complete;
    private final byte[] rawPixels = new byte[PIXEL_CAPACITY_BYTES];
    private final byte[] linearPixels = new byte[MAX_EDGE * MAX_EDGE * 16];
    private final ByteBuffer linearView = ByteBuffer.wrap(linearPixels).order(ByteOrder.LITTLE_ENDIAN);
    @Nullable private CaptureIdentity identity;
    @Nullable private String failure;
    private int x, y, width, height, rowBytes, sceneWidth, sceneHeight;
    private long submitIndex;
    private boolean pending, closed;

    public static boolean enabled() {
        return "1".equals(System.getenv("METALLUM_BENCHMARK"))
                && "1".equals(System.getenv("METALLUM_GI_VISUAL_IMAGE_PROBE"));
    }

    /** Call once during diagnostic setup/warm-up, never from a measured production frame. */
    public static @Nullable GiVisualImageProbe create(final GpuDevice device, final Path directory) {
        if (!enabled()) return null;
        RenderSystem.assertOnRenderThread();
        return new GiVisualImageProbe(device, directory);
    }

    private GiVisualImageProbe(final GpuDevice device, final Path directory) {
        this.directory = directory.toAbsolutePath();
        this.buffer = device.createBuffer(() -> "GI explicit raw HDR image probe (128 KiB)",
                GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST, STAGING_BYTES);
    }

    /** Caller supplies the camera and source encoding belonging to the frame just rendered. */
    public boolean capture(
            final GpuTexture source, final int x, final int y,
            final int width, final int height, final CaptureIdentity identity
    ) {
        RenderSystem.assertOnRenderThread();
        if (closed || pending || failure != null) return false;
        if (width <= 0 || width > MAX_EDGE || height <= 0 || height > MAX_EDGE) {
            throw new IllegalArgumentException("GI image crop exceeds its fixed staging capacity");
        }
        this.identity = java.util.Objects.requireNonNull(identity, "identity");
        this.x = x; this.y = y; this.width = width; this.height = height;
        this.rowBytes = ((width * 8 + 255) / 256) * 256;
        this.sceneWidth = source.getWidth(0); this.sceneHeight = source.getHeight(0);
        this.pending = true;
        try {
            this.submitIndex = MetalCommandEncoder.copyGiVisualImageProbe(
                    source, buffer, x, y, width, height, rowBytes, completion);
            return true;
        } catch (RuntimeException exception) {
            this.pending = false;
            this.failure = exception.toString();
            throw exception;
        }
    }

    public boolean pending() { return pending; }
    public @Nullable String failure() { return failure; }

    private void complete() {
        // Existing Metal destruction queue calls this only after the owning submit retires.
        CaptureIdentity captured = java.util.Objects.requireNonNull(identity, "identity");
        try (GpuBufferSlice.MappedView mapped = buffer.map(true, false)) {
            ByteBuffer source = mapped.data().order(ByteOrder.LITTLE_ENDIAN);
            if (source.getInt(PIXEL_CAPACITY_BYTES) != 1) {
                throw new IllegalStateException("Raw image command buffer did not complete successfully");
            }
            int rawCount = width * height * 8;
            int linearCount = width * height * 16;
            for (int row = 0; row < height; row++) {
                for (int column = 0; column < width; column++) {
                    int inputOffset = row * rowBytes + column * 8;
                    int outputPixel = row * width + column;
                    for (int channel = 0; channel < 4; channel++) {
                        short bits = source.getShort(inputOffset + channel * 2);
                        int rawOffset = outputPixel * 8 + channel * 2;
                        rawPixels[rawOffset] = (byte) bits;
                        rawPixels[rawOffset + 1] = (byte) (bits >>> 8);
                        float value = Float.float16ToFloat(bits);
                        if (!Float.isFinite(value)) {
                            throw new IllegalStateException("Non-finite raw HDR pixel at "
                                    + column + "," + row + " channel=" + channel);
                        }
                        float linear = channel == 3 ? value
                                : decodeScene(value, captured.sourceEncoding());
                        linearView.putFloat(outputPixel * 16 + channel * 4, linear);
                    }
                }
            }
            Path captureDirectory = captured.label().startsWith("motion-")
                    ? directory.resolve("motion") : directory;
            Files.createDirectories(captureDirectory);
            Path rawPath = captureDirectory.resolve(captured.label() + ".rgba16f.bin");
            Path linearPath = captureDirectory.resolve(captured.label() + ".linear-rgba32f.bin");
            try (var output = Files.newOutputStream(rawPath)) { output.write(rawPixels, 0, rawCount); }
            try (var output = Files.newOutputStream(linearPath)) { output.write(linearPixels, 0, linearCount); }
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("schema", "metallum-gi-image-probe-v1");
            metadata.put("identity", captured);
            metadata.put("renderer_submit", submitIndex);
            metadata.put("scene_width", sceneWidth); metadata.put("scene_height", sceneHeight);
            metadata.put("crop_x", x); metadata.put("crop_y", y);
            metadata.put("width", width); metadata.put("height", height);
            metadata.put("gpu_row_bytes", rowBytes);
            metadata.put("raw_format", "RGBA16_FLOAT");
            metadata.put("byte_order", "little_endian");
            metadata.put("row_order", "native_texture_y_ascending");
            metadata.put("raw_file", rawPath.getFileName().toString());
            metadata.put("linear_file", linearPath.getFileName().toString());
            metadata.put("linear_decode", "metallum_hdr_decode_encoding_" + captured.sourceEncoding());
            metadata.put("staging_bytes", STAGING_BYTES);
            Files.writeString(captureDirectory.resolve(captured.label() + ".image.json"),
                    new GsonBuilder().setPrettyPrinting().create().toJson(metadata) + "\n");
            Metallum.LOGGER.info("[GI_IMAGE_PROBE] COMPLETE label={} frame={} submit={} crop={}x{}",
                    captured.label(), captured.renderedFrame(), submitIndex, width, height);
        } catch (IOException | RuntimeException exception) {
            failure = exception.toString();
            Metallum.LOGGER.error("[GI_IMAGE_PROBE] FAILED label={}", captured.label(), exception);
        } finally {
            pending = false;
            identity = null;
            if (closed) buffer.close();
        }
    }

    /** Same sign-preserving extended sRGB transfer used by native HDR scene decoding. */
    static float decodeExtendedSrgb(final float encoded) {
        float magnitude = Math.abs(encoded);
        float result = magnitude <= 0.04045f ? magnitude / 12.92f
                : (float) Math.pow((magnitude + 0.055f) / 1.055f, 2.4);
        return Math.copySign(result, encoded);
    }

    /** Mirrors MetallumHdrEffects.metal::metallum_hdr_decode without changing the raw artifact. */
    static float decodeScene(final float value, final int encoding) {
        return switch (encoding) {
            case 0 -> decodeExtendedSrgb(Math.clamp(value, 0.0f, 1.0f));
            case 1 -> Math.max(decodeExtendedSrgb(value), 0.0f);
            case 2 -> Math.max(value, 0.0f);
            default -> throw new IllegalArgumentException("Unknown HDR source encoding");
        };
    }

    @Override public void close() {
        RenderSystem.assertOnRenderThread();
        closed = true;
        // Keep staging alive until the queued diagnostic completion, then use normal retirement.
        if (!pending) buffer.close();
    }
}
