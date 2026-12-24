package com.metallum.client.metal.render;

import com.metallum.client.lighting.LightFrameSnapshot;
import com.metallum.client.lighting.LightSourceKind;
import com.metallum.client.renderer.temporal.FrameState;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/** Render-thread scratch. A compacted lava light can cover both crust and buried cells. */
final class HeatHazeSources {
    static final int CAPACITY = 128;
    static final int FIRE = 1, CAMPFIRE = 2, LAVA = 3;
    private final BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
    private final int[] x = new int[CAPACITY];
    private final int[] y = new int[CAPACITY];
    private final int[] z = new int[CAPACITY];
    private final int[] kind = new int[CAPACITY];
    private final float[] rank = new float[CAPACITY];
    private long lastTick = Long.MIN_VALUE, world = Long.MIN_VALUE, dimension, registryEpoch;
    private double originX, originY, originZ;
    private int count, worst;

    static int kind(BlockState state) {
        if (state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)) return FIRE;
        if (state.is(Blocks.LAVA)) return LAVA;
        if ((state.is(Blocks.CAMPFIRE) || state.is(Blocks.SOUL_CAMPFIRE))
                && state.getValue(BlockStateProperties.LIT)) return CAMPFIRE;
        return 0;
    }

    void invalidate() {
        lastTick = Long.MIN_VALUE;
        count = 0;
    }

    void collect(ClientLevel level, FrameState frame, LightFrameSnapshot lights) {
        var camera = frame.currentCameraPosition();
        long tick = level.getGameTime();
        if (tick == lastTick && registryEpoch == lights.registryEpoch()
                && world == frame.worldIdentity() && dimension == frame.dimensionIdentity()
                && Math.abs(camera.x() - originX) < 1.0 && Math.abs(camera.y() - originY) < 1.0
                && Math.abs(camera.z() - originZ) < 1.0) return;
        lastTick = tick;
        registryEpoch = lights.registryEpoch();
        world = frame.worldIdentity();
        dimension = frame.dimensionIdentity();
        originX = camera.x();
        originY = camera.y();
        originZ = camera.z();
        count = 0;
        worst = 0;
        var list = lights.lights();
        for (int i = 0; i < list.size(); i++) {
            var light = list.get(i);
            if (light.kind() != LightSourceKind.BLOCK) continue;
            if (Math.abs(light.x() - originX) > 18 || Math.abs(light.z() - originZ) > 18
                    || Math.abs(light.y() - originY) > 18) continue;
            var footprint = light.shadowEmitterFootprint();
            if (light.denseCellEligible() && !footprint.isEmpty()) {
                var blocks = footprint.blocks();
                for (int j = 0; j < blocks.size(); j++) {
                    var b = blocks.get(j);
                    if (!footprint.contains(b.x(), b.y() + 1, b.z())) {
                        offer(level, b.x(), b.y(), b.z(), true);
                    }
                }
            } else {
                offer(level, (int) Math.floor(light.x()), (int) Math.floor(light.y()),
                        (int) Math.floor(light.z()), light.denseCellEligible());
            }
        }
    }

    private void offer(ClientLevel level, int bx, int by, int bz, boolean fluid) {
        double dx = bx + 0.5 - originX, dy = by + 1.0 - originY, dz = bz + 0.5 - originZ;
        float d2 = (float) (dx * dx + dy * dy + dz * dz);
        if (d2 >= (fluid ? 49 : 225)) return;
        // An isolated flame remains visible even beside a large lava lake.
        float score = d2 + (fluid ? 256.0f : 0.0f);
        if (count == CAPACITY && score >= rank[worst]) return;
        int type = kind(level.getBlockState(cursor.set(bx, by, bz)));
        if (type == 0 || !level.getBlockState(cursor.set(bx, by + 1, bz)).isAir()) return;
        int index = count < CAPACITY ? count++ : worst;
        x[index] = bx;
        y[index] = by;
        z[index] = bz;
        kind[index] = type;
        rank[index] = score;
        if (index == worst) {
            for (int i = 0; i < count; i++) if (rank[i] > rank[worst]) worst = i;
        } else if (rank[index] > rank[worst]) {
            worst = index;
        }
    }

    int count() { return count; }
    int x(int i) { return x[i]; }
    int y(int i) { return y[i]; }
    int z(int i) { return z[i]; }
    int kind(int i) { return kind[i]; }
}
