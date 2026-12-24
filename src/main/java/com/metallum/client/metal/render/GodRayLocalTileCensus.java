package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.mojang.blaze3d.buffers.GpuBuffer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;

/**
 * Environment-gated, bounded diagnostic for the local God-Ray far pass.
 *
 * <p>The reduced depth texture is one RGBA32_UINT witness per tile. After the
 * GPU finishes the frame that produced it, this census reads the witness back
 * once every {@value #SAMPLE_INTERVAL_FRAMES} integrated frames and applies
 * the same tile-level early exits as
 * {@code metallum_god_ray_local_multi_edge_integrate_fs}. It never decides
 * pixels or changes the shipping image; it only records how much of the far
 * pass is empty, planar, too thin, or actually reaches the ray traversal.</p>
 */
final class GodRayLocalTileCensus implements AutoCloseable {
    static final String ENABLE_ENV = "METALLUM_LOCAL_GOD_RAYS_TILE_CENSUS";
    static final boolean ENABLED = "1".equals(System.getenv(ENABLE_ENV));

    private static final int MAX_TARGET_WIDTH = 128;
    private static final int MAX_TARGET_HEIGHT = 80;
    private static final int BYTES_PER_TILE = 16;
    private static final int SAMPLE_INTERVAL_FRAMES = 120;
    private static final int VIEW_SAMPLE_COUNT = 12;
    private static final float MAX_TRACE_DISTANCE = 64.0f;

    private final MetalGpuBuffer @Nullable [] readbacks;
    private final Request @Nullable [] pending;
    private final int[] words;
    private final Vector4f viewScratch = new Vector4f();
    private int integratedFrames;
    private boolean closed;

    GodRayLocalTileCensus(final MetalDevice device) {
        if (!ENABLED) {
            this.readbacks = null;
            this.pending = null;
            this.words = new int[0];
            return;
        }
        int slots = MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT;
        long bytes = (long) MAX_TARGET_WIDTH * MAX_TARGET_HEIGHT * BYTES_PER_TILE;
        MetalGpuBuffer[] buffers = new MetalGpuBuffer[slots];
        for (int slot = 0; slot < slots; slot++) {
            buffers[slot] = new MetalGpuBuffer(
                    device,
                    GpuBuffer.USAGE_MAP_READ | GpuBuffer.USAGE_COPY_DST,
                    bytes
            );
        }
        this.readbacks = buffers;
        this.pending = new Request[slots];
        this.words = new int[MAX_TARGET_WIDTH * MAX_TARGET_HEIGHT * 4];
    }

    /**
     * Encodes a no-wait copy of the freshly reduced witness and schedules the
     * CPU classification after that command buffer completes. The caller must
     * have already encoded the depth reduction into {@code encoder}.
     */
    void capture(
            final MetalCommandEncoder encoder,
            final MetalGpuTexture reducedDepth,
            final int sourceWidth,
            final int sourceHeight,
            final int targetWidth,
            final int targetHeight,
            final GodRayLocalProjectedBounds.Rect bounds,
            final Matrix4f inverseProjection,
            final Vector3f cameraOriginView,
            final float farPlane,
            final int sourceCount,
            final long frameId,
            final long submitIndex
    ) {
        MetalGpuBuffer @Nullable [] buffers = this.readbacks;
        Request @Nullable [] requests = this.pending;
        if (!ENABLED || this.closed || buffers == null || requests == null
                || reducedDepth.isClosed()
                || targetWidth <= 0 || targetHeight <= 0
                || targetWidth > MAX_TARGET_WIDTH || targetHeight > MAX_TARGET_HEIGHT
                || bounds.isEmpty() || sourceWidth <= 0 || sourceHeight <= 0) {
            return;
        }
        if ((++this.integratedFrames % SAMPLE_INTERVAL_FRAMES) != 0) {
            return;
        }
        int slot = (int) Math.floorMod(submitIndex, (long) requests.length);
        if (requests[slot] != null) {
            return;
        }
        long requiredBytes = (long) targetWidth * targetHeight * BYTES_PER_TILE;
        if (requiredBytes > buffers[slot].size()) {
            return;
        }
        Request request = new Request(
                new Matrix4f(inverseProjection),
                new Vector3f(cameraOriginView),
                farPlane,
                sourceWidth,
                sourceHeight,
                targetWidth,
                targetHeight,
                bounds.x(),
                bounds.y(),
                bounds.width(),
                bounds.height(),
                sourceCount,
                frameId,
                submitIndex
        );
        requests[slot] = request;
        encoder.copyTextureToBuffer(
                reducedDepth,
                buffers[slot],
                0L,
                () -> this.complete(slot, request),
                0
        );
    }

    private void complete(final int slot, final Request request) {
        Request @Nullable [] requests = this.pending;
        MetalGpuBuffer @Nullable [] buffers = this.readbacks;
        if (requests == null || buffers == null) {
            return;
        }
        requests[slot] = null;
        if (this.closed || buffers[slot].isClosed() || !buffers[slot].hasCpuVisibleStorage()) {
            return;
        }
        try {
            int intCount = request.targetWidth() * request.targetHeight() * 4;
            if (intCount > this.words.length) {
                return;
            }
            ByteBuffer storage = buffers[slot]
                    .sliceStorage(0L, (long) intCount * Integer.BYTES)
                    .order(ByteOrder.nativeOrder());
            for (int index = 0; index < intCount; index++) {
                this.words[index] = storage.getInt(index * Integer.BYTES);
            }
            Stats stats = this.analyze(request);
            Metallum.LOGGER.info(
                    "METALLUM_LOCAL_GOD_RAYS_TILE_CENSUS frame={} submit={} target={}x{} "
                            + "source={}x{} work={},{},{},{} tiles={} empty={} plane={} "
                            + "mixed={} narrow={} invalid={} far={} far_fraction={} "
                            + "rays={} samples={} sources={} source_ray_upper={}",
                    request.frameId(), request.submitIndex(),
                    request.targetWidth(), request.targetHeight(),
                    request.sourceWidth(), request.sourceHeight(),
                    request.boundsX(), request.boundsY(),
                    request.boundsWidth(), request.boundsHeight(),
                    stats.tiles, stats.empty, stats.plane, stats.mixed,
                    stats.narrow, stats.invalid, stats.far,
                    String.format(Locale.ROOT, "%.4f", stats.farFraction()),
                    stats.far, (long) stats.far * VIEW_SAMPLE_COUNT,
                    request.sourceCount(),
                    (long) stats.far * VIEW_SAMPLE_COUNT * request.sourceCount()
            );
        } catch (RuntimeException exception) {
            Metallum.LOGGER.warn(
                    "METALLUM_LOCAL_GOD_RAYS_TILE_CENSUS failed to read the reduced witness",
                    exception
            );
        }
    }

    private Stats analyze(final Request request) {
        int tiles = 0;
        int empty = 0;
        int plane = 0;
        int mixed = 0;
        int narrow = 0;
        int invalid = 0;
        int far = 0;
        int targetWidth = request.targetWidth();
        int minX = request.boundsX();
        int minY = request.boundsY();
        int maxX = Math.min(targetWidth, minX + request.boundsWidth());
        int maxY = Math.min(request.targetHeight(), minY + request.boundsHeight());
        for (int tileY = minY; tileY < maxY; tileY++) {
            for (int tileX = minX; tileX < maxX; tileX++) {
                tiles++;
                int base = (tileY * targetWidth + tileX) * 4;
                int witnessW = this.words[base + 3];
                if (witnessW == 0xffffffff) {
                    empty++;
                    continue;
                }
                if ((witnessW & 0xc0000000) == 0x80000000) {
                    plane++;
                    continue;
                }
                mixed++;
                float minDepth = Float.intBitsToFloat(this.words[base]);
                float maxDepth = Float.intBitsToFloat(this.words[base + 1]);
                int nearestIndex = this.words[base + 2];
                int farthestIndex = witnessW;
                if (!validDepth(minDepth) || !validDepth(maxDepth)) {
                    invalid++;
                    continue;
                }
                if (!this.endpointInto(minDepth, farthestIndex, tileX, tileY, request)) {
                    invalid++;
                    continue;
                }
                float farthestEndpoint = this.lastEndpoint;
                if (!this.endpointInto(maxDepth, nearestIndex, tileX, tileY, request)) {
                    invalid++;
                    continue;
                }
                float nearestEndpoint = this.lastEndpoint;
                float heterogeneity = Math.max(0.75f, nearestEndpoint * 0.02f);
                if (farthestEndpoint <= nearestEndpoint + heterogeneity) {
                    narrow++;
                    continue;
                }
                far++;
            }
        }
        return new Stats(tiles, empty, plane, mixed, narrow, invalid, far);
    }

    private float lastEndpoint;

    private boolean endpointInto(
            final float rawDepth,
            final int sourceIndex,
            final int tileX,
            final int tileY,
            final Request request
    ) {
        float maximumDistance = Math.min(request.farPlane(), MAX_TRACE_DISTANCE);
        if (!Float.isFinite(rawDepth) || rawDepth < 0.0f || rawDepth > 1.0f
                || !Float.isFinite(maximumDistance) || maximumDistance <= 0.0f) {
            return false;
        }
        if (rawDepth <= 1.0e-7f) {
            this.lastEndpoint = maximumDistance;
            return true;
        }
        float u;
        float v;
        if (sourceIndex != 0xffffffff) {
            int width = request.sourceWidth();
            int height = request.sourceHeight();
            int x = sourceIndex % width;
            int y = sourceIndex / width;
            if (x < 0 || y < 0 || y >= height) {
                return false;
            }
            u = (x + 0.5f) / width;
            v = (y + 0.5f) / height;
        } else {
            u = (tileX + 0.5f) / request.targetWidth();
            v = (tileY + 0.5f) / request.targetHeight();
        }
        float ndcX = u * 2.0f - 1.0f;
        float ndcY = v * 2.0f - 1.0f;
        this.viewScratch.set(ndcX, ndcY, rawDepth, 1.0f);
        request.inverseProjection().transform(this.viewScratch);
        if (!finite(this.viewScratch) || Math.abs(this.viewScratch.w) < 1.0e-7f) {
            return false;
        }
        float viewX = this.viewScratch.x / this.viewScratch.w;
        float viewY = this.viewScratch.y / this.viewScratch.w;
        float viewZ = this.viewScratch.z / this.viewScratch.w;
        Vector3f camera = request.cameraOriginView();
        float dx = viewX - camera.x;
        float dy = viewY - camera.y;
        float dz = viewZ - camera.z;
        float distance = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        float result = Math.min(distance, maximumDistance);
        if (!Float.isFinite(result) || !(result > 0.0f)) {
            return false;
        }
        this.lastEndpoint = result;
        return true;
    }

    private static boolean validDepth(final float depth) {
        return Float.isFinite(depth) && depth >= 0.0f && depth <= 1.0f;
    }

    private static boolean finite(final Vector4f value) {
        return Float.isFinite(value.x) && Float.isFinite(value.y)
                && Float.isFinite(value.z) && Float.isFinite(value.w);
    }

    private record Request(
            Matrix4f inverseProjection,
            Vector3f cameraOriginView,
            float farPlane,
            int sourceWidth,
            int sourceHeight,
            int targetWidth,
            int targetHeight,
            int boundsX,
            int boundsY,
            int boundsWidth,
            int boundsHeight,
            int sourceCount,
            long frameId,
            long submitIndex
    ) {
    }

    private record Stats(
            int tiles,
            int empty,
            int plane,
            int mixed,
            int narrow,
            int invalid,
            int far
    ) {
        float farFraction() {
            return this.tiles <= 0 ? 0.0f : (float) this.far / this.tiles;
        }
    }

    @Override
    public void close() {
        if (this.closed) {
            return;
        }
        this.closed = true;
        MetalGpuBuffer @Nullable [] buffers = this.readbacks;
        if (buffers == null) {
            return;
        }
        for (MetalGpuBuffer buffer : buffers) {
            if (buffer != null) {
                buffer.close();
            }
        }
    }
}
