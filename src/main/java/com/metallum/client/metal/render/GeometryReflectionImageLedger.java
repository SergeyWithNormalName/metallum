package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionTraceDiagnostic;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.mtl.MTLRenderCommandEncoder;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Diagnostic counters and selected rays, read only after their owning submit completes. */
final class GeometryReflectionImageLedger implements AutoCloseable {
    private static final int HEADER_BYTES = GeometryReflectionTraceDiagnostic.HEADER_BYTES;
    private static final int RAY_BYTES = GeometryReflectionTraceDiagnostic.PLAYER_RAY_WORDS * Integer.BYTES;
    private static final long SLOT_BYTES = HEADER_BYTES + (long) GeometryReflectionTraceDiagnostic.MAX_PLAYER_RAYS * RAY_BYTES;
    private final Slot[] slots = new Slot[8];
    private final MemorySegment sink;
    private final ExecutorService rayWriter = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("MacLuma reflection ray writer").factory());
    private final Path rayDirectory = Path.of(System.getProperty("metallum.geometryReflection.traceDirectory",
            "reflection-ray-ledger"));
    private long submit = Long.MIN_VALUE;
    private Slot active;
    private MetalCommandEncoder commands;
    private final class Slot {
        final MemorySegment buffer, contents;
        volatile boolean free = true;
        boolean reading;
        int frame, binds, disabledBinds, guards, probeMode;
        long submit, generation, requested, minGeneration, maxGeneration, minSource, maxSource;
        double x, y, z;
        float yaw, pitch;
        String origin = "", target = "", reason = "", probe = "none";
        Slot(MetalDevice device) {
            buffer = allocate(device, SLOT_BYTES);
            contents = MetalNativeBridge.metallum_get_buffer_contents(buffer).reinterpret(SLOT_BYTES);
        }
        void complete() {
            reading = true;
            StringBuilder counts = new StringBuilder();
            for (int i = 0; i < GeometryReflectionTraceDiagnostic.COUNTERS.length; i++) {
                counts.append(' ').append(GeometryReflectionTraceDiagnostic.COUNTERS[i]).append('=')
                        .append(counter(i));
            }
            int guardWord = GeometryReflectionTraceDiagnostic.PAGED_GUARD_WITNESS_WORD;
            if (word(guardWord) != 0) {
                int pixel = word(guardWord + 1);
                counts.append(" witnessed_guard=").append(word(guardWord + 2)).append(',')
                        .append(word(guardWord + 3)).append(',').append(word(guardWord + 4))
                        .append(" witnessed_guard_pixel=").append(pixel & 65535).append(',').append(pixel >>> 16)
                        .append(" witnessed_guard_revision_low=").append(word(guardWord + 5))
                        .append(" guard_failure_pixels=").append(Integer.toUnsignedLong(word(guardWord)));
            }
            int surfaceWord = GeometryReflectionTraceDiagnostic.PAGED_SURFACE_WITNESS_WORD;
            if (word(surfaceWord) != 0) {
                int pixel = word(surfaceWord + 1);
                counts.append(" witnessed_surface_pixel=").append(pixel & 65535).append(',').append(pixel >>> 16)
                        .append(" witnessed_surface_world=").append(point(surfaceWord + 2))
                        .append(" witnessed_surface_flags=").append(Integer.toUnsignedLong(word(surfaceWord + 5)))
                        .append(" witnessed_surface_revision_low=").append(word(surfaceWord + 6))
                        .append(" witnessed_surface_origin=").append(point(surfaceWord + 7))
                        .append(" witnessed_surface_direction=").append(point(surfaceWord + 10))
                        .append(" wrong_surface_pixels=").append(Integer.toUnsignedLong(word(surfaceWord)));
            }
            Metallum.LOGGER.info("REFLECTION_IMAGE_TRACE frame={} submit={} camera={},{},{};{},{} "
                            + "packet_generation={} requested_generation={} packet_origin={} target_origin={} "
                            + "binds={} disabled_binds={} guards={} bind_reason={} guard_probe={} proof_mode={} "
                            + "packet_generation_min={} packet_generation_max={} source_generation_min={} source_generation_max={} "
                            + "ray_origin_space=packet-local{}",
                    frame, submit, x, y, z, yaw, pitch, generation, requested, origin, target,
                    binds, disabledBinds, guards, reason, probe, probeMode,
                    minGeneration, maxGeneration, minSource, maxSource, counts);
            if (probeMode == GeometryReflectionTraceDiagnostic.PLAYER_PROBE) {
                long rays = Math.min(counter(GeometryReflectionTraceDiagnostic.PLAYER_RAY_INDEX),
                        GeometryReflectionTraceDiagnostic.MAX_PLAYER_RAYS);
                rayWriter.execute(() -> writeRays(rays));
            } else {
                free = true;
            }
        }
        private long counter(int index) {
            return Integer.toUnsignedLong(word(4 + index));
        }
        private int word(int index) {
            return contents.getAtIndex(ValueLayout.JAVA_INT, index);
        }
        private String point(int index) {
            return Float.intBitsToFloat(word(index)) + "," + Float.intBitsToFloat(word(index + 1))
                    + "," + Float.intBitsToFloat(word(index + 2));
        }
        private void writeRays(long rays) {
            Path path = rayDirectory.resolve("frame-" + frame + "-submit-" + submit + ".bin");
            try {
                Files.createDirectories(rayDirectory);
                var bytes = contents.asSlice(HEADER_BYTES, rays * RAY_BYTES).asByteBuffer();
                try (var file = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                    while (bytes.hasRemaining()) file.write(bytes);
                }
            } catch (IOException error) {
                Metallum.LOGGER.error("REFLECTION_IMAGE_TRACE_DROPPED frame={} submit={} reason=ray_write_failed",
                        frame, submit, error);
            } finally {
                free = true;
            }
        }
    }
    GeometryReflectionImageLedger(MetalDevice device) {
        sink = allocate(device, HEADER_BYTES);
        try {
            MetalNativeBridge.metallum_get_buffer_contents(sink).reinterpret(HEADER_BYTES).fill((byte) 0);
            for (int i = 0; i < slots.length; i++) slots[i] = new Slot(device);
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }
    private static MemorySegment allocate(MetalDevice device, long bytes) {
        MemorySegment buffer = MetalNativeBridge.metallum_create_buffer(device.metalDeviceHandle(), bytes, 0L);
        if (MetalNativeBridge.isNullHandle(buffer)) throw new IllegalStateException("Reflection image counter allocation failed");
        return buffer;
    }
    void bind(MTLRenderCommandEncoder encoder, MetalCommandEncoder commands, boolean valid,
            long generation, long requested, int px, int py, int pz, int tx, int ty, int tz,
            int guardCount, String reason) {
        if (submit != commands.currentSubmitIndex()) {
            this.commands = commands;
            drainCompleted(commands.completedSubmitIndex());
            submit = commands.currentSubmitIndex(); active = null;
            if ("MEASURE".equals(GeometryReflectionTraceDiagnostic.phase)) {
                for (Slot slot : slots) if (slot.free) { active = slot; break; }
                if (active == null) {
                    Metallum.LOGGER.error("REFLECTION_IMAGE_TRACE_DROPPED frame={} submit={} reason=counter_ring_busy",
                            GeometryReflectionTraceDiagnostic.frame, submit);
                } else {
                    active.free = false;
                    active.reading = false;
                    active.contents.asSlice(0, HEADER_BYTES).fill((byte) 0);
                    active.contents.set(ValueLayout.JAVA_INT, 0L, 1);
                    var proof = GeometryReflectionTraceDiagnostic.probe();
                    active.probeMode = proof.mode();
                    active.contents.set(ValueLayout.JAVA_INT, 4L, proof.mode());
                    active.contents.set(ValueLayout.JAVA_INT,
                            16L + GeometryReflectionTraceDiagnostic.FIRST_BAD_PIXEL_INDEX * Integer.BYTES, -1);
                    for (int index = GeometryReflectionTraceDiagnostic.FIRST_FAILURE_REASON_INDEX;
                            index < GeometryReflectionTraceDiagnostic.COUNTERS.length; index++) {
                        active.contents.set(ValueLayout.JAVA_INT, 16L + index * Integer.BYTES, -1);
                    }
                    active.contents.set(ValueLayout.JAVA_FLOAT, 192L, proof.minX());
                    active.contents.set(ValueLayout.JAVA_FLOAT, 196L, proof.minY());
                    active.contents.set(ValueLayout.JAVA_FLOAT, 200L, proof.minZ());
                    active.contents.set(ValueLayout.JAVA_FLOAT, 208L, proof.maxX());
                    active.contents.set(ValueLayout.JAVA_FLOAT, 212L, proof.maxY());
                    active.contents.set(ValueLayout.JAVA_FLOAT, 216L, proof.maxZ());
                    active.frame = GeometryReflectionTraceDiagnostic.frame;
                    active.submit = submit; active.generation = generation; active.requested = requested;
                    active.minGeneration = Long.MAX_VALUE;
                    active.maxGeneration = Long.MIN_VALUE;
                    active.minSource = Long.MAX_VALUE;
                    active.maxSource = Long.MIN_VALUE;
                    active.x = GeometryReflectionTraceDiagnostic.cameraX; active.y = GeometryReflectionTraceDiagnostic.cameraY;
                    active.z = GeometryReflectionTraceDiagnostic.cameraZ; active.yaw = GeometryReflectionTraceDiagnostic.yaw;
                    active.pitch = GeometryReflectionTraceDiagnostic.pitch;
                    active.origin = px + "," + py + "," + pz;
                    active.target = tx + "," + ty + "," + tz;
                    active.binds = 0; active.disabledBinds = 0; active.guards = 0; active.reason = reason;
                    active.probe = com.metallum.client.lighting.reflection.geometry.GeometryReflectionScene.global()
                            .reflectionImageGuardTelemetry();
                }
            }
        }
        if (active != null) {
            active.binds++;
            active.guards = Math.max(active.guards, guardCount);
            if (valid) {
                active.minGeneration = Math.min(active.minGeneration, generation);
                active.maxGeneration = Math.max(active.maxGeneration, generation);
                active.minSource = Math.min(active.minSource, requested);
                active.maxSource = Math.max(active.maxSource, requested);
            } else {
                active.disabledBinds++;
                active.reason = reason;
            }
        }
        encoder.setBuffer(active == null ? sink : active.buffer, 0,
                GeometryReflectionTraceDiagnostic.BUFFER_SLOT, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
    }
    private void drainCompleted(long completedSubmit) {
        for (Slot slot : slots) {
            if (slot != null && !slot.free && !slot.reading && slot.submit <= completedSubmit) slot.complete();
        }
    }
    @Override public void close() {
        if (commands != null) drainCompleted(commands.completedSubmitIndex());
        rayWriter.close();
        MetalNativeBridge.metallum_release_object(sink);
        for (Slot slot : slots) {
            if (slot == null) continue;
            if (!slot.free) {
                Metallum.LOGGER.error("REFLECTION_IMAGE_TRACE_DROPPED frame={} submit={} reason=submit_not_completed",
                        slot.frame, slot.submit);
            }
            MetalNativeBridge.metallum_release_object(slot.buffer);
        }
    }
}
