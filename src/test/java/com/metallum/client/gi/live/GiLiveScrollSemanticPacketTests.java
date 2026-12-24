package com.metallum.client.gi.live;

import com.metallum.client.gi.field.GiFieldLayout;
import com.metallum.client.gi.semantic.GiSemanticController;
import com.metallum.client.gi.semantic.GiSemanticCoordinates;
import com.metallum.client.gi.semantic.GiSemanticSectionTask;
import com.metallum.client.gi.semantic.GiSemanticTransportFieldView;
import com.metallum.client.gi.semantic.GiSemanticValidity;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.util.Arrays;

/** Behavioral CPU regression for G6 scroll-remap packet freshness and completion admission. */
public final class GiLiveScrollSemanticPacketTests {
    private static final String DIMENSION = "minecraft:overworld";
    private static final ValueLayout.OfInt LE_INT = ValueLayout.JAVA_INT.withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfLong LE_LONG = ValueLayout.JAVA_LONG.withOrder(ByteOrder.LITTLE_ENDIAN);

    private GiLiveScrollSemanticPacketTests() {
    }

    public static void main(final String[] arguments) {
        remapDefersTheLiveAssemblerCopyUntilCurrentTransport();
        mutationAfterRemapRejectsOldEpochAndRefreshesSuccessor();
        busyRejectAndRetryDoNotInventCompletionReceipts();
        System.out.println("G6 scroll semantic packet CPU regression passed");
    }

    private static void remapDefersTheLiveAssemblerCopyUntilCurrentTransport() {
        GiSemanticController controller = new GiSemanticController();
        Object world = new Object();
        controller.openWorld(world, DIMENSION);
        controller.advanceMaterialAtlasEpoch(java.util.List.of());
        publishKnownEmptySection(controller, world, -1, -1, -1);
        GiSemanticTransportFieldView field = requireNonNull(controller.transportField(world));
        GiLiveEpoch firstEpoch = epoch(41L, field);
        GiLiveGpuResources.requireMatchingField(firstEpoch, field);

        GiLiveGpuResources.SemanticPacketState packetState =
                new GiLiveGpuResources.SemanticPacketState();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment packet = arena.allocate(
                    GiSemanticTransportFieldView.PAYLOAD_BYTES, Long.BYTES
            );
            packet.fill((byte) 0x5a);
            require(packetState.refreshForTransport(
                            firstEpoch.version(), true, field, 0, packet),
                    "initial G6 preparation did not serialize the current field");
            require(packetState.validSurfaceCount() == 0
                            && packetState.unknownCellCount()
                                    == GiSemanticTransportFieldView.CELL_COUNT - 4096,
                    "initial semantic packet counts did not match the accepted empty section");
            byte[] previousPacket = packet.toArray(ValueLayout.JAVA_BYTE);

            long previousClipmap = field.clipmapGeneration();
            long previousContent = field.contentGeneration();
            require(controller.updateCamera(world, 2, 0, 0),
                    "fixture camera move did not scroll the near semantic field");
            publishKnownEmptySection(controller, world, 1, -1, -1);
            require(field.clipmapGeneration() == previousClipmap + 1L
                            && field.contentGeneration() > previousContent
                            && field.nearOriginX() == -14,
                    "single scroll/mutation did not advance the live field identity once");
            GiLiveEpoch currentEpoch = epoch(42L, field);
            GiLiveGpuResources.requireMatchingField(currentEpoch, field);

            packetState.beginScrollRemap(currentEpoch.version());
            require(packetState.semanticPacketGeneration() == 0L
                            && packetState.preparedCellGeneration() == currentEpoch.version()
                            && packetState.validSurfaceCount() == 0
                            && packetState.unknownCellCount() == 0
                            && Arrays.equals(previousPacket, packet.toArray(ValueLayout.JAVA_BYTE)),
                    "source-free scroll remap copied, scanned, or claimed fresh semantic bytes");

            expectIllegalArgument(
                    () -> GiLiveGpuResources.requireMatchingField(firstEpoch, field),
                    "pre-scroll epoch was allowed to refresh the live transport packet"
            );
            require(packetState.semanticPacketGeneration() == 0L
                            && Arrays.equals(previousPacket, packet.toArray(ValueLayout.JAVA_BYTE)),
                    "rejected stale epoch mutated the deferred packet or freshness state");
            require(!GiLiveGpuResources.invalidPreparationState(
                            false, packetState.preparedCellGeneration(), currentEpoch.version()),
                    "successful remap preparation did not authorize its first non-preparing batch");

            require(packetState.refreshForTransport(
                            currentEpoch.version(), false, field, 0, packet),
                    "first current transport batch did not copy the stale semantic packet");
            require(packetState.semanticPacketGeneration() == currentEpoch.version()
                            && packetState.validSurfaceCount() == 0
                            && packetState.unknownCellCount()
                                    == GiSemanticTransportFieldView.CELL_COUNT - 4096,
                    "transport refresh did not produce current packet generation and counts");

            int exposedCell = GiFieldLayout.cellIndex(31, 0, 0,
                    GiSemanticTransportFieldView.EDGE);
            long exposedOffset = (long) exposedCell * GiSemanticTransportFieldView.CELL_BYTES;
            require(Byte.toUnsignedInt(packet.get(ValueLayout.JAVA_BYTE, exposedOffset + 14L))
                            == GiSemanticValidity.KNOWN_EMPTY.abiId(),
                    "first transport packet omitted the newly exposed accepted field bytes");

            byte[] refreshedPacket = packet.toArray(ValueLayout.JAVA_BYTE);
            require(!packetState.refreshForTransport(
                            currentEpoch.version(), false, field, 0, packet),
                    "repeat current transport batch serialized the same field a second time");
            require(Arrays.equals(refreshedPacket, packet.toArray(ValueLayout.JAVA_BYTE)),
                    "packet reuse changed bytes without a new field generation");

            MemorySegment header = arena.allocate(GiLiveLayout.HEADER_BYTES, Long.BYTES);
            GiLiveGpuResources.writeHeader(
                    header, currentEpoch, 0,
                    packetState.validSurfaceCount(), packetState.unknownCellCount(),
                    1L, 2L, GiLiveLayout.ResetKind.SCROLL,
                    GiLiveLayout.FLAG_INCREMENTAL_BRICKS | GiLiveLayout.FLAG_PRESERVE_EXACT,
                    1, 1L, 0L
            );
            require(header.get(LE_INT, GiLiveLayout.HEADER_VALID_SURFACE_COUNT_OFFSET) == 0
                            && header.get(LE_INT, GiLiveLayout.HEADER_UNKNOWN_CELL_COUNT_OFFSET)
                                    == GiSemanticTransportFieldView.CELL_COUNT - 4096
                            && header.get(LE_LONG, GiLiveLayout.HEADER_FIELD_GENERATION_OFFSET)
                                    == currentEpoch.version(),
                    "transport header did not carry the refreshed counts and epoch");
            for (int index = 0; index < 9; index++) {
                GiLiveEpoch.Origin origin = currentEpoch.origin(index / 3);
                int coordinate = switch (index % 3) {
                    case 0 -> origin.x();
                    case 1 -> origin.y();
                    default -> origin.z();
                };
                require(header.get(LE_INT,
                                GiLiveLayout.HEADER_ORIGIN_0_X_OFFSET + (long) index * Integer.BYTES)
                                == coordinate,
                        "transport header origin diverged from the current field at component " + index);
            }
            require(field.clipmapGeneration() == currentEpoch.clipmapGeneration()
                            && field.nearOriginX() == currentEpoch.cascade0Origin().x(),
                    "packet refresh repeated or advanced the atlas scroll");
        }
    }

    private static void mutationAfterRemapRejectsOldEpochAndRefreshesSuccessor() {
        GiSemanticController controller = new GiSemanticController();
        Object world = new Object();
        controller.openWorld(world, DIMENSION);
        controller.advanceMaterialAtlasEpoch(java.util.List.of());
        publishKnownEmptySection(controller, world, -1, -1, -1);
        GiSemanticTransportFieldView field = requireNonNull(controller.transportField(world));
        GiLiveGpuResources.SemanticPacketState packetState =
                new GiLiveGpuResources.SemanticPacketState();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment packet = arena.allocate(
                    GiSemanticTransportFieldView.PAYLOAD_BYTES, Long.BYTES
            );
            packet.fill((byte) 0x33);
            GiLiveEpoch initialEpoch = epoch(80L, field);
            GiLiveGpuResources.requireMatchingField(initialEpoch, field);
            require(packetState.refreshForTransport(
                            initialEpoch.version(), true, field, 0, packet),
                    "mutation fixture did not seed the actual semantic packet");

            require(controller.updateCamera(world, 2, 0, 0),
                    "mutation fixture did not perform its single atlas scroll");
            publishKnownEmptySection(controller, world, 1, -1, -1);
            GiLiveEpoch remapEpoch = epoch(81L, field);
            GiLiveGpuResources.requireMatchingField(remapEpoch, field);
            long remapClipmap = field.clipmapGeneration();
            int[] remapOrigins = fieldOrigins(field);
            packetState.beginScrollRemap(remapEpoch.version());
            byte[] packetBeforeMutation = packet.toArray(ValueLayout.JAVA_BYTE);

            publishKnownEmptySection(controller, world, 1, 0, -1);
            GiLiveEpoch successor = epoch(82L, field);
            require(field.clipmapGeneration() == remapClipmap
                            && Arrays.equals(remapOrigins, fieldOrigins(field)),
                    "content mutation repeated the already-completed atlas scroll");
            expectIllegalArgument(
                    () -> GiLiveGpuResources.requireMatchingField(remapEpoch, field),
                    "pre-mutation remap epoch was accepted after live content changed"
            );
            require(packetState.semanticPacketGeneration() == 0L
                            && packetState.preparedCellGeneration() == remapEpoch.version()
                            && Arrays.equals(packetBeforeMutation,
                                    packet.toArray(ValueLayout.JAVA_BYTE)),
                    "stale post-remap epoch changed packet bytes or freshness state");
            require(GiLiveGpuResources.invalidPreparationState(
                            false, packetState.preparedCellGeneration(), successor.version()),
                    "old remap preparation receipt leaked into its content successor");

            GiLiveGpuResources.requireMatchingField(successor, field);
            require(packetState.refreshForTransport(
                            successor.version(), true, field, 0, packet),
                    "current successor did not serialize the mutated live field");
            require(packetState.semanticPacketGeneration() == successor.version()
                            && packetState.preparedCellGeneration() == successor.version()
                            && packetState.unknownCellCount()
                                    == GiSemanticTransportFieldView.CELL_COUNT - 4608,
                    "successor transport did not refresh packet generation and semantic counts");
            require(field.clipmapGeneration() == remapClipmap
                            && Arrays.equals(remapOrigins, fieldOrigins(field)),
                    "successor packet refresh shifted the atlas a second time");
        }
    }

    private static void busyRejectAndRetryDoNotInventCompletionReceipts() {
        GiLiveEpoch epoch = syntheticEpoch(70L);
        GiLiveGpuResources.SemanticPacketState packetState =
                new GiLiveGpuResources.SemanticPacketState();
        packetState.beginScrollRemap(epoch.version());
        packetState.rejectPreparedSubmit();
        require(GiLiveGpuResources.invalidPreparationState(
                        false, packetState.preparedCellGeneration(), epoch.version()),
                "rejected remap left a false prepared-cascade receipt");

        GiLiveCompletionTracker completion = new GiLiveCompletionTracker();
        GiLiveDirtyScheduler scheduler = new GiLiveDirtyScheduler(8, 2);
        scheduler.rotateEpoch(epoch);
        require(scheduler.enqueue(epoch, 17, GiLiveUpdateClass.BLOCK, 1L)
                        == GiLiveDirtyScheduler.OfferResult.ENQUEUED,
                "retry fixture did not enqueue its transport brick");
        long packetGenerationBeforeBusy = packetState.semanticPacketGeneration();
        long preparedGenerationBeforeBusy = packetState.preparedCellGeneration();
        require(!GiLiveCoordinator.nativeSubmissionAccepted(GiLiveLayout.STATUS_BUSY)
                        && !completion.pending()
                        && completion.classify(epoch, false, epoch.version(), 4L, 2L)
                                == GiLiveCompletionTracker.State.IDLE
                        && scheduler.telemetry().pending() == 1
                        && packetState.semanticPacketGeneration() == packetGenerationBeforeBusy
                        && packetState.preparedCellGeneration() == preparedGenerationBeforeBusy,
                "BUSY submission invented a packet, queue, or completion receipt");

        int[] bricks = new int[GiLiveLayout.MAX_BRICKS_PER_SUBMIT];
        GiLiveUpdateClass[] classes = new GiLiveUpdateClass[bricks.length];
        int count = scheduler.drainTo(epoch, 1L, bricks, classes);
        require(count == 1 && bricks[0] == 17,
                "rejection fixture did not drain the intended transport brick");
        require(!GiLiveCoordinator.nativeSubmissionAccepted(GiLiveLayout.STATUS_REJECTED)
                        && scheduler.retryBatch(epoch, bricks, count)
                                == GiLiveDirtyScheduler.CompletionResult.COMPLETED
                        && !completion.pending()
                        && completion.classify(epoch, false, epoch.version(), 4L, 2L)
                                == GiLiveCompletionTracker.State.IDLE
                        && scheduler.telemetry().pending() == 1
                        && scheduler.telemetry().inFlight() == 0,
                "rejected transport generated a completion receipt or lost retry ownership");

        count = scheduler.drainTo(epoch, 2L, bricks, classes);
        require(count == 1 && bricks[0] == 17
                        && GiLiveCoordinator.nativeSubmissionAccepted(GiLiveLayout.STATUS_OK)
                        && scheduler.completeBatch(epoch, bricks, count)
                                == GiLiveDirtyScheduler.CompletionResult.COMPLETED,
                "retry did not preserve the original transport work after rejection");
        completion.admit(count, 0, false, 1L << bricks[0], epoch.version(), 4L, 2L);
        require(completion.classify(epoch, false, epoch.version(), 5L, 2L)
                        == GiLiveCompletionTracker.State.COMPLETED_CURRENT,
                "successful retry did not produce its exact single-dispatch completion receipt");
    }

    private static void publishKnownEmptySection(
            final GiSemanticController controller,
            final Object world,
            final int sectionX,
            final int sectionY,
            final int sectionZ
    ) {
        long key = GiSemanticCoordinates.sectionKey(sectionX, sectionY, sectionZ);
        GiSemanticSectionTask task = requireNonNull(
                controller.beginSectionTask(world, DIMENSION, key)
        );
        var candidate = requireNonNull(controller.createAuthoritativeEmptyCandidate(task));
        require(controller.publishAccepted(candidate),
                "fixture's authoritative empty section was not accepted");
    }

    private static GiLiveEpoch epoch(
            final long version,
            final GiSemanticTransportFieldView field
    ) {
        return new GiLiveEpoch(
                version, field.world().dimensionId(), field.worldGeneration(),
                field.resourceEpoch(), field.materialEpoch(), field.clipmapGeneration(),
                field.paletteGeneration(), field.contentGeneration(), 1L, 1L, 1L,
                origin(field, 0), origin(field, 1), origin(field, 2)
        );
    }

    private static GiLiveEpoch.Origin origin(
            final GiSemanticTransportFieldView field,
            final int cascade
    ) {
        int offset = cascade * 3;
        return new GiLiveEpoch.Origin(
                field.originComponent(offset), field.originComponent(offset + 1),
                field.originComponent(offset + 2)
        );
    }

    private static int[] fieldOrigins(final GiSemanticTransportFieldView field) {
        int[] origins = new int[9];
        for (int index = 0; index < origins.length; index++) {
            origins[index] = field.originComponent(index);
        }
        return origins;
    }

    private static GiLiveEpoch syntheticEpoch(final long version) {
        return new GiLiveEpoch(
                version, DIMENSION, 1L, 1L, 1L, 1L, 1L, 1L, 1L, 1L, 1L,
                new GiLiveEpoch.Origin(-32, -32, -32),
                new GiLiveEpoch.Origin(-64, -64, -64),
                new GiLiveEpoch.Origin(-128, -128, -128)
        );
    }

    private static <T> T requireNonNull(final T value) {
        if (value == null) throw new AssertionError("G6 packet regression fixture is unavailable");
        return value;
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void expectIllegalArgument(final Runnable action, final String message) {
        try {
            action.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError(message);
    }
}
