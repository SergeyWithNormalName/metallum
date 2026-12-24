package com.metallum.client.gi.live;

import com.metallum.client.gi.source.GiDirectSourceLayout;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

/** Prepared CPU/header regression; no native context, Metal work or timing claim. */
public final class GiPreservedEnvironmentPacketTests {
    private static final ValueLayout.OfInt I = ValueLayout.JAVA_INT.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfLong L = ValueLayout.JAVA_LONG.withOrder(ByteOrder.LITTLE_ENDIAN);

    public static void main(String[] args) throws Exception {
        GiLiveEpoch epoch = new GiLiveEpoch(12L, "test:preserved_environment", 1L, 2L,
                3L, 4L, 5L, 6L, 7L, 8L, 10L,
                new GiLiveEpoch.Origin(-64, -32, -16),
                new GiLiveEpoch.Origin(-128, -64, -32),
                new GiLiveEpoch.Origin(-256, -128, -64));
        require(GiLiveCoordinator.classifyIncrementalObservation(false, true, true)
                        == GiLiveUpdateClass.FULL_RESET,
                "environment change lost FULL_RESET attribution");
        require(GiLiveCoordinator.compatibleEnvironmentSuccessor(false, true, true, true, 9L, 10L),
                "compatible environment successor lost preservation");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment header = arena.allocate(GiLiveLayout.HEADER_BYTES, Long.BYTES);
            for (int cascade = 0; cascade < 3; cascade++) {
                int cell = GiDirectSourceLayout.cellSizeBlocks(cascade);
                for (int signedCells : new int[] {-31, -8, 0, 8, 31}) {
                    int physical = epoch.origin(cascade).x() - signedCells * cell;
                    require(GiLiveCoordinator.physicalScrollComponentCompatible(cascade,
                                    epoch.origin(cascade).x(), physical),
                            "valid physical overlap rejected");
                    int flags = GiLiveLayout.FLAG_INCREMENTAL_BRICKS
                            | GiLiveLayout.FLAG_PREPARE_CASCADE | GiLiveLayout.FLAG_PRESERVE_EXACT;
                    if (signedCells != 0) flags |= GiLiveLayout.FLAG_SCROLL_REMAP;
                    GiLiveGpuResources.writeHeader(header, epoch, cascade, 0, 0,
                            GiLiveGpuResources.epochSourceStamp(epoch), 123L,
                            GiLiveLayout.ResetKind.EXPLICIT, flags, 0, 0L,
                            GiLiveLayout.ALL_BRICKS_MASK);
                    require(header.get(I, GiLiveLayout.HEADER_FLAGS_OFFSET) == flags
                                    && header.get(I, GiLiveLayout.HEADER_CASCADE_INDEX_OFFSET) == cascade
                                    && header.get(L, GiLiveLayout.HEADER_ENVIRONMENT_EPOCH_OFFSET) == 10L
                                    && header.get(L, GiLiveLayout.HEADER_RESERVED_1_OFFSET) == -1L
                                    && header.get(L, GiLiveLayout.HEADER_RESERVED_0_OFFSET) == 0L
                                    && header.get(I, GiLiveLayout.HEADER_RESERVED_32_OFFSET) == 0,
                            "preserved environment preparation changed flags, epoch or ALL64 work");
                    for (long basis : new long[] {0L, -1L}) {
                        long remapped = GiLiveCoordinator.scrollRetainedExactMask(
                                basis, cascade, signedCells * cell, 0, 0);
                        require(GiLiveCoordinator.requiredToConverge(remapped, -1L) == -1L,
                                "remap shrank environment rebuild requirement");
                        if (basis == 0L) require(remapped == 0L, "empty basis manufactured coverage");
                    }
                }
                for (int signedCells : new int[] {-32, 32}) {
                    require(!GiLiveCoordinator.physicalScrollComponentCompatible(cascade,
                                    epoch.origin(cascade).x(),
                                    epoch.origin(cascade).x() - signedCells * cell),
                            "non-overlap must take r1 nonpreserving reset");
                }
                GiLiveGpuResources.writeHeader(header, epoch, cascade, 0, 0,
                        GiLiveGpuResources.epochSourceStamp(epoch), 123L,
                        GiLiveLayout.ResetKind.TELEPORT,
                        GiLiveLayout.FLAG_INCREMENTAL_BRICKS | GiLiveLayout.FLAG_PREPARE_CASCADE,
                        0, 0L, -1L);
                require((header.get(I, GiLiveLayout.HEADER_FLAGS_OFFSET)
                                & (GiLiveLayout.FLAG_PRESERVE_EXACT | GiLiveLayout.FLAG_SCROLL_REMAP)) == 0,
                        "structural/non-overlap reset retained a remap");
            }
        }
        // The header test alone cannot establish the actual caller's flags. Require r3's
        // call in the FULL_RESET branch before return, and the unchanged native rejection.
        String coordinator = Files.readString(Path.of(
                "src/main/java/com/metallum/client/gi/live/GiLiveCoordinator.java"));
        int branch = coordinator.indexOf("if (!this.observed || this.activeUpdateClass == GiLiveUpdateClass.FULL_RESET)");
        int remap = coordinator.indexOf("if (this.observed && this.preserveExact) computePhysicalScrollPlan(field);", branch);
        require(branch >= 0 && remap > branch && remap < coordinator.indexOf("return;", branch),
                "actual FULL_RESET planner lacks preserved physical remap");
        String nativeSource = Files.readString(Path.of("src/main/native/gi/GiLive.swift"));
        int guard = nativeSource.indexOf("guard dxBlocks == 0, dyBlocks == 0, dzBlocks == 0,");
        int end = nativeSource.indexOf("retainedExact = retainedExactBrickMasks[cascade]", guard);
        require(guard >= 0 && end > guard
                        && !nativeSource.substring(guard, end).contains("retainedExactBrickMasks[cascade] == 0")
                        && nativeSource.substring(guard, end).contains("G6 live reject retained origin mismatch"),
                "native guard was weakened or zero exact mask used as an origin exemption");
        System.out.println("GiPreservedEnvironmentPacketTests: PASS (CPU/header/source only)");
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
