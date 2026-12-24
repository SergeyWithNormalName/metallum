package com.metallum.client.benchmark;

import com.metallum.Metallum;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** Explicit, non-attested live-simulation diagnostic on the runner's disposable world only. */
final class NightStabilityWorkload {
    private final AtomicBoolean taskPending = new AtomicBoolean();
    private final boolean lightProfile;
    private final boolean simulationEnabled;
    private boolean routeOwnsPose;
    private final BlockState[] originalBlocks = new BlockState[8];
    private volatile String failure;
    private volatile boolean active;
    private volatile boolean restored;
    private volatile int serverTicks;
    private volatile int mutationEvents;
    private boolean cloneValidated;
    private double originX, originY, originZ;
    private float originYaw, originPitch;
    private int startServerTick;
    private boolean started;
    private boolean finishing;

    private NightStabilityWorkload(boolean lightProfile, boolean simulationEnabled) {
        this.lightProfile = lightProfile;
        this.simulationEnabled = simulationEnabled;
    }

    static NightStabilityWorkload fromEnvironment() {
        if (!"1".equals(System.getenv("METALLUM_NIGHT_STABILITY"))) return null;
        String profile = System.getenv("METALLUM_NIGHT_STABILITY_PROFILE");
        if (profile == null || profile.isBlank()) profile = "heavy";
        if (profile.equals("static")) {
            if (!"1".equals(System.getenv("METALLUM_BENCHMARK"))) {
                throw new IllegalArgumentException("Static stability control requires the benchmark runner");
            }
            return new NightStabilityWorkload(true, false);
        }
        if (!profile.equals("light") && !profile.equals("heavy")) {
            throw new IllegalArgumentException("METALLUM_NIGHT_STABILITY_PROFILE must be static, light, or heavy");
        }
        if (!"1".equals(System.getenv("METALLUM_BENCHMARK"))
                || !"1".equals(System.getenv("METALLUM_GPU_TIMING_DETAIL"))) {
            throw new IllegalArgumentException("Live simulation stability workload requires the diagnostic benchmark; never Tier C");
        }
        return new NightStabilityWorkload(profile.equals("light"), true);
    }

    boolean isLightProfile() { return this.lightProfile && this.simulationEnabled; }
    boolean isStaticProfile() { return !this.simulationEnabled; }

    void start(Minecraft mc, double x, double y, double z, float yaw, float pitch, boolean routeOwnsPose) {
        if (started) throw new IllegalStateException("Live stability diagnostic requires one segment");
        started = true;
        this.routeOwnsPose = routeOwnsPose;
        originX = x; originY = y; originZ = z; originYaw = yaw; originPitch = pitch;
        if (!simulationEnabled) {
            restored = true;
            Metallum.LOGGER.info(
                    "METALLUM_NIGHT_STABILITY EVENT=STATIC simulation_frozen=true scene_mutations=0 route_motion=true non_attested=true"
            );
            return;
        }
        var server = mc.getSingleplayerServer();
        if (server == null || mc.player == null) {
            failure = "live stability requires an integrated server";
            return;
        }
        var playerId = mc.player.getUUID();
        var dimension = mc.player.level().dimension();
        server.executeIfPossible(() -> {
            try {
                verifyClone(server.getWorldPath(LevelResource.ROOT),
                        System.getenv("METALLUM_NIGHT_WORLD_PATH"),
                        System.getenv("METALLUM_NIGHT_WORLD_TOKEN"));
                ServerLevel level = server.getLevel(dimension);
                if (level == null || server.getPlayerList().getPlayer(playerId) == null) {
                    failure = "live stability server world unavailable";
                    return;
                }
                for (int i = 0; i < originalBlocks.length; i++) {
                    originalBlocks[i] = level.getBlockState(position(i));
                }
                cloneValidated = true;
                startServerTick = server.getTickCount();
                server.tickRateManager().setFrozen(false);
                active = true;
                Metallum.LOGGER.info(
                        "METALLUM_NIGHT_STABILITY EVENT=START simulation_frozen=false lights=8 camera_span_blocks={} profile={} non_attested=true",
                        lightProfile ? 8 : 32, lightProfile ? "light" : "heavy"
                );
            } catch (Exception e) {
                failure = "live stability start: " + e.getClass().getSimpleName();
            }
        });
    }

    static void verifyClone(Path world, String expectedPath, String token) throws Exception {
        Path loaded = world.toRealPath();
        if (expectedPath == null || token == null || token.isBlank()
                || !loaded.equals(Path.of(expectedPath).toRealPath())
                || !loaded.getFileName().toString().startsWith("MetallumBenchmark-")
                || !Files.readString(loaded.resolve(".metallum-benchmark-owner")).trim().equals(token)) {
            throw new IllegalStateException("loaded world is not the runner-owned disposable clone");
        }
    }

    private BlockPos position(int index) {
        double yaw = Math.toRadians(originYaw);
        double distance = 6.0 + 3.0 * (index / 4);
        double across = -3.0 + 2.0 * (index % 4);
        return BlockPos.containing(originX - Math.sin(yaw) * distance + Math.cos(yaw) * across,
                Math.floor(originY), originZ + Math.cos(yaw) * distance + Math.sin(yaw) * across);
    }

    static double offset(int frame) {
        // Continuous out-and-back travel crosses section and clipmap boundaries without teleport.
        double phase = (Math.floorMod(frame, 600) / 600.0) * Math.PI * 2.0;
        return offset(frame, 16.0);
    }

    static double offset(int frame, double amplitude) {
        double phase = (Math.floorMod(frame, 600) / 600.0) * Math.PI * 2.0;
        return amplitude * (1.0 - Math.cos(phase));
    }

    static int restorationFrame(int measuredFrames) {
        if (measuredFrames <= 1) return 0;
        int minimumLiveFrames = Math.min(120, measuredFrames - 1);
        return Math.max(minimumLiveFrames, measuredFrames - 600);
    }

    void applyCamera(Minecraft mc, int frame) {
        if (!active || finishing || mc.player == null) return;
        double x = originX + offset(frame, lightProfile ? 4.0 : 16.0);
        float yaw = originYaw + (float)(15.0 * Math.sin(frame * Math.PI * 2.0 / 600.0));
        mc.player.setPos(x, originY, originZ);
        mc.player.xOld = x; mc.player.yOld = originY; mc.player.zOld = originZ;
        mc.player.setDeltaMovement(0.0, 0.0, 0.0);
        mc.player.setYRot(yaw); mc.player.yRotO = yaw;
        mc.player.setXRot(originPitch); mc.player.xRotO = originPitch;
    }

    void step(Minecraft mc, int frame, int totalFrames) {
        if (!simulationEnabled || !started || restored || finishing) return;
        if (frame >= restorationFrame(totalFrames)) {
            restore(mc);
            return;
        }
        if (!active || frame % 30 != 0 || !taskPending.compareAndSet(false, true)) return;
        var server = mc.getSingleplayerServer();
        var playerId = mc.player == null ? null : mc.player.getUUID();
        var dimension = mc.level == null ? null : mc.level.dimension();
        if (server == null || playerId == null || dimension == null) {
            taskPending.set(false);
            failure = "live stability client world unavailable";
            return;
        }
        double x = originX + offset(frame, lightProfile ? 4.0 : 16.0);
        float yaw = originYaw + (float)(15.0 * Math.sin(frame * Math.PI * 2.0 / 600.0));
        server.executeIfPossible(() -> {
            try {
                var player = server.getPlayerList().getPlayer(playerId);
                var level = server.getLevel(dimension);
                if (player == null || level == null) throw new IllegalStateException("world changed");
                if (server.tickRateManager().isFrozen()) throw new IllegalStateException("simulation unexpectedly frozen");
                if (!this.routeOwnsPose) {
                    player.teleportTo(level, x, originY, originZ, Set.<Relative>of(), yaw, originPitch, true);
                    player.setDeltaMovement(0.0, 0.0, 0.0);
                }
                if (!lightProfile && frame % 60 == 0) {
                    boolean placed = (frame / 60) % 2 == 1;
                    for (int i = 0; i < originalBlocks.length; i++) {
                        var pos = position(i);
                        if (placed) {
                            level.setBlock(pos, Blocks.GLOWSTONE.defaultBlockState(), Block.UPDATE_ALL);
                        } else {
                            // Real block destruction updates meshes, neighbours and block lighting.
                            level.destroyBlock(pos, false);
                        }
                    }
                    mutationEvents++;
                    Metallum.LOGGER.info("METALLUM_NIGHT_STABILITY EVENT=EDIT frame={} action={} blocks=8 server_ticks={}",
                            frame, placed ? "place" : "destroy", server.getTickCount() - startServerTick);
                }
                serverTicks = server.getTickCount() - startServerTick;
            } catch (RuntimeException e) {
                failure = "live stability step: " + e.getClass().getSimpleName();
            } finally {
                taskPending.set(false);
            }
        });
    }

    void restore(Minecraft mc) {
        if (!started || finishing) return;
        finishing = true;
        active = false;
        if (!simulationEnabled) {
            restored = true;
            return;
        }
        var server = mc.getSingleplayerServer();
        if (server == null || mc.player == null || mc.level == null) {
            failure = "live stability restore world unavailable";
            return;
        }
        var playerId = mc.player.getUUID();
        var dimension = mc.level.dimension();
        server.executeIfPossible(() -> {
            try {
                // Executed after start on the same server queue. A rejected ownership check
                // must never freeze, teleport or otherwise mutate the loaded world.
                if (!cloneValidated) return;
                var level = server.getLevel(dimension);
                var player = server.getPlayerList().getPlayer(playerId);
                if (level == null || player == null) throw new IllegalStateException("world changed");
                if (!lightProfile) {
                    for (int i = 0; i < originalBlocks.length; i++) {
                        if (originalBlocks[i] != null) level.setBlock(position(i), originalBlocks[i], Block.UPDATE_ALL);
                    }
                }
                serverTicks = server.getTickCount() - startServerTick;
                server.tickRateManager().setFrozen(true);
                if (!this.routeOwnsPose) {
                    player.teleportTo(level, originX, originY, originZ, Set.<Relative>of(), originYaw, originPitch, true);
                    player.setDeltaMovement(0.0, 0.0, 0.0);
                }
                restored = true;
                Metallum.LOGGER.info("METALLUM_NIGHT_STABILITY EVENT=END server_ticks={} edit_events={} restored=true non_attested=true",
                        serverTicks, mutationEvents);
            } catch (RuntimeException e) {
                failure = "live stability restore: " + e.getClass().getSimpleName();
            }
        });
    }

    String failure() { return failure; }

    String finalFailure() {
        if (!simulationEnabled) return null;
        if (failure != null) return failure;
        if (!restored || serverTicks < 20) {
            return "live stability lacks restoration or 20 live server ticks";
        }
        if (lightProfile && mutationEvents != 0) {
            return "light stability unexpectedly changed blocks";
        }
        if (!lightProfile && mutationEvents < 4) {
            return "heavy live stability lacks four block edit events";
        }
        return null;
    }
}
