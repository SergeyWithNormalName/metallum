package com.metallum.client.compat.sodium;

import com.metallum.Metallum;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionAccess;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionScene;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionTerrainPagePublisher;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntBinaryOperator;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.ChunkBuildOutput;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobResult;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobTyped;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.tasks.ChunkBuilderMeshingTask;
import net.caffeinemc.mods.sodium.client.render.chunk.translucent_sorting.SortBehavior;
import net.caffeinemc.mods.sodium.client.world.LevelSlice;
import net.caffeinemc.mods.sodium.client.world.cloned.ClonedChunkSectionCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/** Runs stock Sodium meshing against a verified live halo, without a renderer-owned section. */
public final class GeometryReflectionDetachedTerrainSource {
    private static final boolean RECEIPTS = Boolean.getBoolean("metallum.geometryReflection.pageSourceReceipts");
    private static final int FULL_COLUMNS = (1 << 9) - 1;
    private static final int MAX_RESIDENT = 64;
    private static final int MAX_IN_FLIGHT = 10;
    private static final int START_BUDGET = 4;
    private static final long TIMEOUT_NANOS = 750_000_000L;

    public enum Attempt { STARTED, DEFERRED_BUDGET, UNAVAILABLE }

    @FunctionalInterface
    public interface Scheduler {
        ChunkJobTyped<?, ?> schedule(ChunkBuilderMeshingTask task, Consumer<ChunkJobResult<ChunkBuildOutput>> callback);
    }

    private record InputChange(String reason, int x, int y, int z) { }

    private record Inputs(long key, boolean sky, int physical, int rawBlocks, int rawLight, int missingSections,
            int missingBlockLight, int missingSkyLight, LevelChunk[] columns, LevelChunkSection[] sections,
            DataLayer[] blockLight, DataLayer[] skyLight) {
        boolean complete() {
            return physical == FULL_COLUMNS && rawBlocks == FULL_COLUMNS && missingSections == 0
                    && missingBlockLight == 0 && missingSkyLight == 0;
        }

        InputChange firstChange(ClientLevel level) {
            var light = level.getLightEngine();
            var blocks = light.getLayerListener(LightLayer.BLOCK);
            var skies = sky ? light.getLayerListener(LightLayer.SKY) : null;
            int x = SectionPos.x(key), y = SectionPos.y(key), z = SectionPos.z(key);
            int column = 0;
            for (int dz = -1; dz <= 1; dz++) {
                for (int dx = -1; dx <= 1; dx++, column++) {
                    int cx = x + dx, cz = z + dz;
                    LevelChunk chunk = loaded(level, cx, cz);
                    if (chunk != columns[column] || chunk == null)
                        return new InputChange(chunk == null ? "client_column_missing" : "client_column_replaced", cx, y, cz);
                    for (int dy = -1; dy <= 1; dy++) {
                        int lane = column * 3 + dy + 1;
                        int sy = y + dy;
                        SectionPos pos = SectionPos.of(cx, sy, cz);
                        if (section(level, chunk, sy) != sections[lane]) return new InputChange("physical_section", cx, sy, cz);
                        if (blocks.getDataLayerData(pos) != blockLight[lane]) return new InputChange("block_light", cx, sy, cz);
                        if (skies != null && skies.getDataLayerData(pos) != skyLight[lane])
                            return new InputChange("sky_light", cx, sy, cz);
                    }
                }
            }
            return null;
        }
    }

    private static final class Request {
        final Inputs inputs;
        final RenderSection owner;
        final GeometryReflectionTerrainPagePublisher.Ticket ticket;
        final long expires;
        ChunkJobTyped<?, ?> job;
        boolean cancelled;
        Request(Inputs inputs, RenderSection owner, GeometryReflectionTerrainPagePublisher.Ticket ticket) {
            this.inputs = inputs;
            this.owner = owner;
            this.ticket = ticket;
            this.expires = System.nanoTime() + TIMEOUT_NANOS;
        }
    }

    private record Completion(Request request, GeometryReflectionTerrainPagePublisher.Capture capture) { }

    private final ClientLevel level;
    private final GeometryReflectionScene scene;
    private final Map<Long, Request> pending = new HashMap<>(), resident = new HashMap<>();
    private final Map<Long, String> observed = new HashMap<>();
    private final ArrayDeque<Completion> completions = new ArrayDeque<>();
    private int starts, receipts;
    private boolean closed;

    public GeometryReflectionDetachedTerrainSource(ClientLevel level, GeometryReflectionScene scene) {
        this.level = level;
        this.scene = scene;
    }

    public static boolean observesMissingOwner() {
        return RECEIPTS || GeometryReflectionRuntime.detachedTerrainEnabled();
    }

    public void beginFrame() { starts = receipts = 0; }

    public Attempt noRenderOwner(long key, IntBinaryOperator trackerFlags, int frame, Vector3dc camera,
            SortBehavior sortBehavior, Scheduler scheduler) {
        boolean enabled = GeometryReflectionRuntime.detachedTerrainEnabled();
        boolean canStart = starts < START_BUDGET
                && pending.size() < MAX_IN_FLIGHT && resident.size() < MAX_RESIDENT;
        if (!enabled && (!RECEIPTS || receipts >= 8)) return Attempt.UNAVAILABLE;
        Inputs inputs = observe(level, key, trackerFlags);
        if (RECEIPTS && receipts < 8) receipt(inputs, frame);
        if (!enabled || !inputs.complete()) return Attempt.UNAVAILABLE;
        if (!canStart) return Attempt.DEFERRED_BUDGET;
        RenderSection owner = new RenderSection(null, SectionPos.x(key), SectionPos.y(key), SectionPos.z(key));
        var ticket = scene.beginDetachedTerrainPageTask(level, key, owner, frame);
        if (ticket == null) {
            sourceReceipt("rejected", "ticket", frame, key, null);
            return Attempt.UNAVAILABLE;
        }
        var context = LevelSlice.prepare(level, SectionPos.of(key), new ClonedChunkSectionCache(level));
        InputChange changed = inputs.firstChange(level);
        if (context == null || context.getOrigin().asLong() != key || changed != null) {
            sourceReceipt("rejected", changed == null ? "context" : changed.reason(), frame, key, changed);
            scene.discardTerrainPageTask(ticket);
            return Attempt.UNAVAILABLE;
        }
        var task = new ChunkBuilderMeshingTask(owner, frame, new Vector3d(camera), context, sortBehavior, false, false);
        ((GeometryReflectionAccess.Task)task).metallum$terrainPageTicket(ticket);
        var request = new Request(inputs, owner, ticket);
        pending.put(key, request);
        try {
            request.job = scheduler.schedule(task, result -> completed(request, result));
        } catch (RuntimeException rejected) {
            sourceReceipt("rejected", "scheduler", frame, key, null);
            pending.remove(key);
            scene.discardTerrainPageTask(ticket);
            return Attempt.UNAVAILABLE;
        }
        starts++;
        sourceReceipt("queued", "complete", frame, key, null);
        return Attempt.STARTED;
    }

    private void completed(Request request, ChunkJobResult<ChunkBuildOutput> result) {
        GeometryReflectionTerrainPagePublisher.Capture capture = null;
        try {
            ChunkBuildOutput output = result.unwrap();
            if (output != null) {
                try {
                    if (output.section == request.owner && output.submitTime == request.ticket.submitTime())
                        capture = ((GeometryReflectionAccess.Output)output).metallum$terrainPageTake();
                } finally { output.destroy(); }
            }
        } catch (RuntimeException failedBuild) {
            // Sodium logs worker task failures. The reflection cell remains unknown.
        }
        synchronized (completions) {
            if (!closed && !request.cancelled) {
                completions.addLast(new Completion(request, capture));
                return;
            }
        }
        if (capture != null) capture.release();
    }

    public void finishFrame() {
        resident.values().removeIf(request -> {
            long key = request.inputs.key();
            if (!scene.detachedTerrainResident(level, key, request.owner)) return true;
            InputChange changed = request.inputs.firstChange(level);
            if (changed == null) return false;
            sourceReceipt("revoked", changed.reason(), request.ticket.submitTime(), key, changed);
            scene.retireDetachedTerrainPage(level, key, request.owner);
            return true;
        });
        Completion completion;
        while ((completion = poll()) != null) {
            Request request = completion.request();
            long key = request.inputs.key();
            var capture = completion.capture();
            boolean current = pending.remove(key, request);
            request.job = null;
            try {
                String rejected = !current ? "request_superseded"
                        : capture == null || capture.ticket() != request.ticket || !capture.valid() ? "capture" : null;
                InputChange changed = rejected == null ? request.inputs.firstChange(level) : null;
                if (changed != null) rejected = changed.reason();
                if (rejected == null && !scene.terrainPageTaskCurrent(request.ticket, request.owner, key)) rejected = "epoch";
                if (rejected == null && scene.publishDetachedTerrainPageCapture(capture, request.owner)) {
                    resident.put(key, request);
                    sourceReceipt("accepted", "complete", request.ticket.submitTime(), key, null);
                } else {
                    sourceReceipt("rejected", rejected == null ? "page_admission" : rejected, request.ticket.submitTime(), key, changed);
                    scene.discardTerrainPageTask(request.ticket);
                }
            } finally {
                if (capture != null) capture.release();
            }
        }
        long now = System.nanoTime();
        pending.values().removeIf(request -> {
            if (now - request.expires < 0
                    && scene.terrainPageTaskCurrent(request.ticket, request.owner, request.inputs.key())) return false;
            sourceReceipt("cancelled", now - request.expires >= 0 ? "timeout" : "epoch",
                    request.ticket.submitTime(), request.inputs.key(), null);
            cancel(request);
            return true;
        });
    }

    public void close() {
        synchronized (completions) { closed = true; }
        for (Request request : pending.values()) cancel(request);
        pending.clear();
        for (Request request : resident.values())
            scene.retireDetachedTerrainPage(level, request.inputs.key(), request.owner);
        resident.clear();
        Completion completion;
        while ((completion = poll()) != null) {
            if (completion.capture() != null) completion.capture().release();
        }
    }

    private Completion poll() {
        synchronized (completions) { return completions.pollFirst(); }
    }

    private void cancel(Request request) {
        synchronized (completions) { request.cancelled = true; }
        if (request.job != null) request.job.setCancelled();
        scene.discardTerrainPageTask(request.ticket);
    }

    private void receipt(Inputs inputs, int frame) {
        if (observed.size() >= 512) observed.clear();
        String state = Integer.toHexString(inputs.physical()) + ',' + Integer.toHexString(inputs.rawBlocks())
                + ',' + Integer.toHexString(inputs.rawLight()) + ',' + Integer.toHexString(inputs.missingSections())
                + ',' + Integer.toHexString(inputs.missingBlockLight())
                + ',' + Integer.toHexString(inputs.missingSkyLight());
        if (state.equals(observed.put(inputs.key(), state))) return;
        receipts++;
        Metallum.LOGGER.info("GEOMETRY_REFLECTION_SODIUM_HALO frame={} section={},{},{} full_raw_block_raw_light_missing_section_missing_block_missing_sky={} complete={}",
                frame, SectionPos.x(inputs.key()), SectionPos.y(inputs.key()), SectionPos.z(inputs.key()), state, inputs.complete());
    }

    private static void sourceReceipt(String state, String reason, int frame, long key, InputChange change) {
        if (!RECEIPTS) return;
        String input = change == null ? "-" : change.x() + "," + change.y() + "," + change.z();
        Metallum.LOGGER.info("GEOMETRY_REFLECTION_DETACHED_SOURCE state={} frame={} key={} reason={} dependency={} ns={}",
                state, frame, key, reason, input, System.nanoTime());
    }

    private static Inputs observe(ClientLevel level, long key, IntBinaryOperator trackerFlags) {
        int x = SectionPos.x(key), y = SectionPos.y(key), z = SectionPos.z(key);
        var light = level.getLightEngine();
        boolean sky = level.dimensionType().hasSkyLight();
        var columns = new LevelChunk[9];
        var sections = new LevelChunkSection[27];
        var blockLight = new DataLayer[27];
        var skyLight = new DataLayer[27];
        int physical = 0, rawBlocks = 0, rawLight = 0, missingSections = 0, missingBlock = 0, missingSky = 0, column = 0;
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++, column++) {
                int cx = x + dx, cz = z + dz;
                int flags = trackerFlags.applyAsInt(cx, cz);
                if ((flags & 1) != 0) rawBlocks |= 1 << column;
                if ((flags & 2) != 0) rawLight |= 1 << column;
                LevelChunk chunk = columns[column] = loaded(level, cx, cz);
                if (chunk == null) continue;
                physical |= 1 << column;
                for (int dy = -1; dy <= 1; dy++) {
                    int lane = column * 3 + dy + 1;
                    SectionPos pos = SectionPos.of(cx, y + dy, cz);
                    sections[lane] = section(level, chunk, y + dy);
                    if (sections[lane] == null && y + dy >= level.getMinSectionY() && y + dy <= level.getMaxSectionY())
                        missingSections |= 1 << lane;
                    blockLight[lane] = light.getLayerListener(LightLayer.BLOCK).getDataLayerData(pos);
                    if (blockLight[lane] == null) missingBlock |= 1 << lane;
                    if (sky) {
                        skyLight[lane] = light.getLayerListener(LightLayer.SKY).getDataLayerData(pos);
                        if (skyLight[lane] == null) missingSky |= 1 << lane;
                    }
                }
            }
        }
        return new Inputs(key, sky, physical, rawBlocks, rawLight, missingSections, missingBlock, missingSky,
                columns, sections, blockLight, skyLight);
    }

    private static LevelChunk loaded(ClientLevel level, int x, int z) {
        return level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false);
    }

    private static LevelChunkSection section(ClientLevel level, LevelChunk chunk, int y) {
        int index = level.getSectionIndexFromSectionY(y);
        return index < 0 || index >= chunk.getSections().length ? null : chunk.getSections()[index];
    }
}
