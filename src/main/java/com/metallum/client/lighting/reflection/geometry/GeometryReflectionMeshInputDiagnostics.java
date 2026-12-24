package com.metallum.client.lighting.reflection.geometry;

import com.metallum.Metallum;
import com.metallum.client.compat.sodium.SodiumRelightCauseTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import java.util.HashMap;
import java.util.Map;

/** Bounded source evidence only: four cells and their one-block meshing halo, never force loads. */
public final class GeometryReflectionMeshInputDiagnostics {
    private record Inputs(boolean loaded, long blocks, long blockLight, long skyLight, int blockEntities, int[] states) {
        @Override public String toString() { return "Inputs[loaded=" + loaded + ", blocks=" + blocks
                + ", blockLight=" + blockLight + ", skyLight=" + skyLight + ", blockEntities=" + blockEntities + "]"; }
    }
    private record Mesh(long positions, long sampling, long light, long tint, int triangles, boolean valid) {}
    private record Accepted(Object world, Inputs inputs, Mesh mesh, long task, long epoch) {}
    private static final Map<Long, Accepted> LAST = new HashMap<>();
    private static final Map<Long, Accepted> DIRTY = new HashMap<>();
    private static int events;
    private GeometryReflectionMeshInputDiagnostics() {}

    private static boolean watched(long key) {
        int x = SectionPos.x(key), y = SectionPos.y(key), z = SectionPos.z(key);
        return z == 8 && (x == 14 || x == 15) && (y == 3 || y == 4);
    }
    public static void accepted(Object world, long key, GeometryReflectionScene.Candidate candidate) {
        if (!GeometryReflectionTraceDiagnostic.ENABLED || !watched(key) || !(world instanceof ClientLevel level)
                || candidate == null) return;
        Accepted next = new Accepted(world, inputs(level, key), mesh(candidate), candidate.stamp().task(), candidate.stamp().sourceEpoch());
        Accepted before = DIRTY.remove(key);
        if (before != null && before.world == world && events < 64) {
            Metallum.LOGGER.info("REFLECTION_IMAGE_MESH_ACCEPT phase={} frame={} section={},{},{} "
                            + "task={} epoch={} old_inputs={} new_inputs={} input_delta={} old_mesh={} new_mesh={} mesh_delta={}",
                    GeometryReflectionTraceDiagnostic.phase, GeometryReflectionTraceDiagnostic.frame,
                    SectionPos.x(key), SectionPos.y(key), SectionPos.z(key), next.task, next.epoch,
                    before.inputs, next.inputs, inputDelta(before.inputs, next.inputs), before.mesh, next.mesh,
                    meshDelta(before.mesh, next.mesh));
        }
        LAST.put(key, next);
    }
    public static void dirty(Object world, long key, GeometryReflectionScene.Candidate current) {
        if (!GeometryReflectionTraceDiagnostic.ENABLED || !watched(key) || !(world instanceof ClientLevel level)
                || !"MEASURE".equals(GeometryReflectionTraceDiagnostic.phase) || events >= 64) return;
        events++;
        Inputs now = inputs(level, key);
        Accepted before = LAST.get(key);
        if (before != null && before.world != world) before = null;
        if (before != null) DIRTY.putIfAbsent(key, before);
        String site = StackWalker.getInstance().walk(frames -> frames
                .filter(f -> !f.getClassName().startsWith("com.metallum.client.lighting.reflection.geometry."))
                .limit(12).map(f -> f.getClassName() + "." + f.getMethodName())
                .collect(java.util.stream.Collectors.joining("<-")));
        Metallum.LOGGER.info("REFLECTION_IMAGE_DIRTY_INPUT phase=MEASURE frame={} section={},{},{} "
                        + "relight_cause={} old_inputs={} now_inputs={} input_delta={} old_mesh={} current_mesh={} block_changes={} site={}",
                GeometryReflectionTraceDiagnostic.frame, SectionPos.x(key), SectionPos.y(key), SectionPos.z(key),
                SodiumRelightCauseTracker.classify(SectionPos.x(key), SectionPos.y(key), SectionPos.z(key)),
                before == null ? "unavailable" : before.inputs, now,
                before == null ? "unavailable" : inputDelta(before.inputs, now),
                before == null ? "unavailable" : before.mesh, current == null ? "unavailable" : mesh(current),
                before == null ? "unavailable" : blockChanges(key, before.inputs, now), site);
    }
    private static String blockChanges(long key, Inputs a, Inputs b) {
        StringBuilder changes = new StringBuilder(); int count = 0;
        for (int index = 0; index < a.states.length; index++) if (a.states[index] != b.states[index]) {
            if (count++ < 8) {
                if (!changes.isEmpty()) changes.append('|');
                changes.append(SectionPos.x(key) * 16 + index / (18 * 18) - 1).append(',')
                        .append(SectionPos.y(key) * 16 + index / 18 % 18 - 1).append(',')
                        .append(SectionPos.z(key) * 16 + index % 18 - 1).append(':')
                        .append(a.states[index] < 0 ? "unloaded" : Block.stateById(a.states[index]))
                        .append("->").append(b.states[index] < 0 ? "unloaded" : Block.stateById(b.states[index]));
            }
        }
        return "count:" + count + ";" + changes.toString().replace(' ', '_');
    }
    private static String inputDelta(Inputs a, Inputs b) {
        return "loaded=" + (a.loaded && b.loaded) + ",blocks=" + (a.blocks != b.blocks)
                + ",block_light=" + (a.blockLight != b.blockLight) + ",sky_light=" + (a.skyLight != b.skyLight)
                + ",block_entities=" + (a.blockEntities != b.blockEntities);
    }
    private static String meshDelta(Mesh a, Mesh b) {
        return "positions=" + (a.positions != b.positions) + ",sampling=" + (a.sampling != b.sampling)
                + ",light=" + (a.light != b.light) + ",tint=" + (a.tint != b.tint)
                + ",triangles=" + (a.triangles != b.triangles) + ",valid=" + (a.valid != b.valid);
    }
    private static long mix(long hash, int value) { return (hash ^ Integer.toUnsignedLong(value)) * 1099511628211L; }
    private static Inputs inputs(ClientLevel level, long key) {
        long blocks = 1469598103934665603L, blockLight = blocks, skyLight = blocks;
        int sx = SectionPos.x(key), sy = SectionPos.y(key), sz = SectionPos.z(key), entities = 0;
        boolean loaded = true;
        int[] states = new int[18 * 18 * 18]; int stateIndex = 0;
        LevelChunk[][] chunks = new LevelChunk[3][3];
        for (int x = -1; x <= 1; x++) for (int z = -1; z <= 1; z++)
            chunks[x + 1][z + 1] = level.getChunkSource().getChunk(sx + x, sz + z, ChunkStatus.FULL, false);
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = -1; x <= 16; x++) for (int y = -1; y <= 16; y++) for (int z = -1; z <= 16; z++) {
            pos.set(sx * 16 + x, sy * 16 + y, sz * 16 + z);
            LevelChunk chunk = chunks[x < 0 ? 0 : x == 16 ? 2 : 1][z < 0 ? 0 : z == 16 ? 2 : 1];
            if (chunk == null) { loaded = false; states[stateIndex++] = -1; blocks = mix(blocks, -1); continue; }
            int state = Block.getId(chunk.getBlockState(pos)); states[stateIndex++] = state;
            blocks = mix(blocks, state);
            blockLight = mix(blockLight, level.getBrightness(LightLayer.BLOCK, pos));
            skyLight = mix(skyLight, level.getBrightness(LightLayer.SKY, pos));
            if (chunk.getBlockEntities().containsKey(pos)) entities++;
        }
        return new Inputs(loaded, blocks, blockLight, skyLight, entities, states);
    }
    private static Mesh mesh(GeometryReflectionScene.Candidate candidate) {
        long p = 1469598103934665603L, s = p, l = p, c = p;
        for (float[] triangle : candidate.triangles()) for (int i = 0; i < triangle.length; i++) {
            int bits = Float.floatToRawIntBits(triangle[i]);
            if (i < 12 && i % 4 != 3) p = mix(p, bits);
            else if (i >= 12 && i < 24 && i % 4 >= 2) l = mix(l, bits);
            else if (i >= 24 && i % 4 != 3) c = mix(c, bits);
            else s = mix(s, bits);
        }
        if (candidate.provenance() != null) for (var q : candidate.provenance()) {
            s = mix(s, q.solidPass() ? 1 : 0); s = mix(s, q.compactMaterial());
        }
        return new Mesh(p, s, l, c, candidate.triangles().length, candidate.valid());
    }
}
