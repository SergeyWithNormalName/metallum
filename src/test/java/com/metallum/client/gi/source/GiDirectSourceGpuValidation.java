package com.metallum.client.gi.source;

import com.metallum.client.lighting.LightWorldToken;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.mtl.MTLCommandBuffer;
import com.metallum.client.metal.render.mtl.MTLCommandQueue;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

/** Source/bundled private-texture validation for the bounded G3 field. */
public final class GiDirectSourceGpuValidation {
    private static final ValueLayout.OfInt LE_INT = ValueLayout.JAVA_INT
            .withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfLong LE_LONG = ValueLayout.JAVA_LONG
            .withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfFloat LE_FLOAT = ValueLayout.JAVA_FLOAT
            .withOrder(ByteOrder.LITTLE_ENDIAN);
    private static final ValueLayout.OfShort LE_SHORT = ValueLayout.JAVA_SHORT
            .withOrder(ByteOrder.LITTLE_ENDIAN);

    private GiDirectSourceGpuValidation() {
    }

    public static void main(final String[] args) throws Exception {
        String expectedMode = args.length == 1 ? args[0] : "source";
        MemorySegment device = MetalNativeBridge.metallum_create_system_default_device();
        require(!MetalNativeBridge.isNullHandle(device), "Metal device is unavailable");
        MemorySegment layer = MemorySegment.NULL;
        MTLCommandQueue queue = null;
        try {
            layer = MetalNativeBridge.metallum_create_metal_layer(device, 1.0);
            require(!MetalNativeBridge.isNullHandle(layer), "Metal layer creation failed");
            queue = MTLCommandQueue.create(device, layer);
            validateField(device, queue);
            validateScrollDependentInjection(device, queue);
            validateRoundedSourceEndpointExclusion(device, queue);
            validateAcceptedFloorFaceVisibility(device, queue);
            validateBatchCapacity(device, queue);
            validateMetadataOnlyRelabel(device, queue);
            validateMetadataOnlyRelabelBusyRetry(device, queue);
            validateWrongThread(device, queue);
            validateReleaseWhileInFlight(device, queue);
            System.out.println("G3 bounded direct-source Metal validation passed (" + expectedMode + ")");
        } finally {
            if (queue != null) queue.close();
            if (!MetalNativeBridge.isNullHandle(layer)) MetalNativeBridge.metallum_release_object(layer);
            MetalNativeBridge.metallum_release_device_caches(device);
            MetalNativeBridge.metallum_release_object(device);
        }
    }

    /**
     * Characterizes the cross-batch geometry dependency at the player-world C0 brick pair.
     * Brick 21 contains the receiver; brick 37 contains the stone blocker. The bounded native
     * writer applies geometry before injection only within one batch, so updating brick 37 alone
     * must leave brick 21's previous direct field stale until brick 21 is explicitly reinjected.
     */
    private static void validateScrollDependentInjection(
            final MemorySegment device,
            final MTLCommandQueue queue
    ) {
        final int[][] receiverBrick = {{1, 1, 1}};
        final int[][] blockerBrick = {{1, 1, 2}};
        final int[][] torchBrick = {{2, 1, 2}};
        final int[][] initialBricks = {{1, 1, 1}, {1, 1, 2}, {2, 1, 2}};
        final int receiverX = 11, receiverY = 14, receiverZ = 13;
        final int blockerX = 15, blockerY = 14, blockerZ = 16;
        final int torchX = 16, torchY = 14, torchZ = 16;

        try (Arena arena = Arena.ofShared();
             GiDirectSourceGpuResources resources = GiDirectSourceGpuResources.create(
                     device, queue.nativeHandle(), 1801L,
                     MetalNativeBridge::metallum_gi_direct_source_release_context_v1)) {
            require(resources != null, "G3 scroll-dependency context creation failed");

            Packet open = scrollDependencyPacket(arena, 1801L, 1L, initialBricks,
                    receiverX, receiverY, receiverZ, blockerX, blockerY, blockerZ,
                    torchX, torchY, torchZ, 1, true);
            GiDirectSourceGpuResources.Capture openCapture = encodeAndCapture(
                    resources, queue, open, 0, receiverZ);
            short[] openDirect = openCapture.directRgbaFloat16();
            int plusX = captureFaceCell(1, receiverX, receiverY);
            int plusZ = captureFaceCell(5, receiverX, receiverY);
            require(half(openDirect[plusX]) > 0.70F && half(openDirect[plusZ]) > 0.70F,
                    "open torch-to-receiver control did not inject both supported faces");
            require(half(openDirect[plusX + 1]) > 0.18F
                            && half(openDirect[plusX + 2]) > 0.02F,
                    "open control lost the torch's warm RGB profile");

            // A later geometry batch makes the path opaque, but does not own the receiver brick.
            Packet blockerUpdate = scrollDependencyPacket(arena, 1801L, 2L, blockerBrick,
                    receiverX, receiverY, receiverZ, blockerX, blockerY, blockerZ,
                    torchX, torchY, torchZ, 2, false);
            GiDirectSourceGpuResources.Capture staleCapture = encodeAndCapture(
                    resources, queue, blockerUpdate, 0, receiverZ);
            short[] staleDirect = staleCapture.directRgbaFloat16();
            Packet blockerReadback = scrollDependencyPacket(arena, 1801L, 3L, blockerBrick,
                    receiverX, receiverY, receiverZ, blockerX, blockerY, blockerZ,
                    torchX, torchY, torchZ, 2, false);
            GiDirectSourceGpuResources.Capture blockerCapture = encodeAndCapture(
                    resources, queue, blockerReadback, 0, blockerZ);
            require(Byte.toUnsignedInt(blockerCapture.geometryState()[blockerY * 32 + blockerX]) == 2,
                    "blocker geometry update did not publish CONTENT");
            require(half(staleDirect[plusX]) > 0.70F && half(staleDirect[plusZ]) > 0.70F,
                    "cross-batch stale direct fixture no longer reproduces");

            // Reinjecting the receiver after the blocker geometry is current must fail closed.
            Packet receiverReplay = scrollDependencyPacket(arena, 1801L, 4L, receiverBrick,
                    receiverX, receiverY, receiverZ, blockerX, blockerY, blockerZ,
                    torchX, torchY, torchZ, 2, true);
            GiDirectSourceGpuResources.Capture blockedCapture = encodeAndCapture(
                    resources, queue, receiverReplay, 0, receiverZ);
            short[] blockedDirect = blockedCapture.directRgbaFloat16();
            require(isZeroCell(blockedDirect, plusX) && isZeroCell(blockedDirect, plusZ),
                    "receiver reinjection did not honor the current CONTENT blocker");

            // Positive control: reopen the blocker cell, then explicitly reinject the receiver.
            Packet reopen = scrollDependencyPacket(arena, 1801L, 5L, blockerBrick,
                    receiverX, receiverY, receiverZ, blockerX, blockerY, blockerZ,
                    torchX, torchY, torchZ, 1, false);
            encodeAndCapture(resources, queue, reopen, 0, blockerZ);
            Packet receiverOpenReplay = scrollDependencyPacket(arena, 1801L, 6L, receiverBrick,
                    receiverX, receiverY, receiverZ, blockerX, blockerY, blockerZ,
                    torchX, torchY, torchZ, 1, true);
            GiDirectSourceGpuResources.Capture reopenedCapture = encodeAndCapture(
                    resources, queue, receiverOpenReplay, 0, receiverZ);
            short[] reopenedDirect = reopenedCapture.directRgbaFloat16();
            require(half(reopenedDirect[plusX]) > 0.70F && half(reopenedDirect[plusZ]) > 0.70F,
                    "open-path positive control did not recover after blocker removal");

            // Unknown and fallback are conservative blockers, just like CONTENT here.
            long conservativeEpoch = 7L;
            for (int state : new int[]{0, 3}) {
                Packet conservativeBlocker = scrollDependencyPacket(arena, 1801L, conservativeEpoch++,
                        blockerBrick, receiverX, receiverY, receiverZ,
                        blockerX, blockerY, blockerZ, torchX, torchY, torchZ, state, false);
                encodeAndCapture(resources, queue, conservativeBlocker, 0, blockerZ);
                Packet conservativeReplay = scrollDependencyPacket(arena, 1801L, conservativeEpoch++,
                        receiverBrick, receiverX, receiverY, receiverZ,
                        blockerX, blockerY, blockerZ, torchX, torchY, torchZ, state, true);
                GiDirectSourceGpuResources.Capture conservativeCapture = encodeAndCapture(
                        resources, queue, conservativeReplay, 0, receiverZ);
                short[] conservativeDirect = conservativeCapture.directRgbaFloat16();
                require(isZeroCell(conservativeDirect, plusX) && isZeroCell(conservativeDirect, plusZ),
                        "UNKNOWN/FALLBACK blocker state " + state + " did not fail closed");
            }
        }
    }

    private static Packet scrollDependencyPacket(
            final Arena arena,
            final long world,
            final long content,
            final int[][] bricksToWrite,
            final int receiverX, final int receiverY, final int receiverZ,
            final int blockerX, final int blockerY, final int blockerZ,
            final int torchX, final int torchY, final int torchZ,
            final int blockerState,
            final boolean includeSource
    ) {
        int sourceCount = includeSource ? 1 : 0;
        MemorySegment header = arena.allocate(GiDirectSourceGpuResources.HEADER_BYTES, Long.BYTES);
        MemorySegment bricks = arena.allocate((long) bricksToWrite.length
                * GiDirectSourceGpuResources.BRICK_BYTES, Long.BYTES);
        MemorySegment cells = arena.allocate((long) bricksToWrite.length * 512L
                * GiDirectSourceGpuResources.CELL_BYTES, Long.BYTES);
        MemorySegment sources = arena.allocate(Math.max(1L,
                (long) sourceCount * GiDirectSourceGpuResources.SOURCE_BYTES), Long.BYTES)
                .asSlice(0L, (long) sourceCount * GiDirectSourceGpuResources.SOURCE_BYTES);
        header.fill((byte) 0);
        bricks.fill((byte) 0);
        cells.fill((byte) 0);
        header.set(LE_INT, 0L, GiDirectSourceGpuResources.ABI_VERSION);
        header.set(LE_INT, 4L, GiDirectSourceGpuResources.HEADER_BYTES);
        header.set(LE_LONG, 8L, world);
        header.set(LE_LONG, 16L, 1L);
        header.set(LE_LONG, 24L, 1L);
        header.set(LE_LONG, 32L, content);
        header.set(LE_LONG, 40L, 1L);
        header.set(LE_LONG, 48L, 1L);
        header.set(LE_INT, 144L, bricksToWrite.length);
        header.set(LE_INT, 148L, sourceCount);

        int receiverBrickIndex = -1;
        for (int index = 0; index < bricksToWrite.length; index++) {
            int bx = bricksToWrite[index][0], by = bricksToWrite[index][1], bz = bricksToWrite[index][2];
            long brickOffset = (long) index * GiDirectSourceGpuResources.BRICK_BYTES;
            bricks.set(LE_INT, brickOffset, 0);
            bricks.set(LE_INT, brickOffset + 4L, bx);
            bricks.set(LE_INT, brickOffset + 8L, by);
            bricks.set(LE_INT, brickOffset + 12L, bz);
            boolean sourceBrick = bx == 1 && by == 1 && bz == 1;
            bricks.set(LE_INT, brickOffset + 16L, 0);
            bricks.set(LE_INT, brickOffset + 20L, includeSource && sourceBrick ? 1 : 0);
            bricks.set(LE_LONG, brickOffset + 24L, content + index);
            if (sourceBrick) receiverBrickIndex = index;

            long cellBase = (long) index * 512L * GiDirectSourceGpuResources.CELL_BYTES;
            for (int local = 0; local < 512; local++) {
                cells.set(ValueLayout.JAVA_BYTE,
                        cellBase + (long) local * GiDirectSourceGpuResources.CELL_BYTES + 8L,
                        (byte) 1); // authoritative EMPTY by default
            }
            setScrollDependencyCell(cells, cellBase, bx, by, bz,
                    receiverX, receiverY, receiverZ, 2, true);
            setScrollDependencyCell(cells, cellBase, bx, by, bz,
                    blockerX, blockerY, blockerZ, blockerState, false);
            setScrollDependencyCell(cells, cellBase, bx, by, bz,
                    torchX, torchY, torchZ, 2, false);
        }
        if (includeSource) {
            require(receiverBrickIndex >= 0, "source packet omitted receiver brick 21");
            putFloat4(sources, 0L, 16.5F, 14.5F, 16.5F, 12.0F);
            putFloat4(sources, 16L, 1.0F, 0.26F, 0.035F, 2.855057F);
        }
        GiDirectSourceGpuResources.PreparedBatch batch = new GiDirectSourceGpuResources.PreparedBatch(
                header, bricks, cells, sources, bricksToWrite.length, sourceCount);
        return new Packet(header, bricks, cells, sources, batch);
    }

    private static void setScrollDependencyCell(
            final MemorySegment cells, final long cellBase,
            final int brickX, final int brickY, final int brickZ,
            final int worldX, final int worldY, final int worldZ,
            final int state, final boolean receiver
    ) {
        if (worldX / 8 != brickX || worldY / 8 != brickY || worldZ / 8 != brickZ) return;
        int x = worldX & 7, y = worldY & 7, z = worldZ & 7;
        long cell = cellBase + (long) ((z * 8 + y) * 8 + x) * GiDirectSourceGpuResources.CELL_BYTES;
        cells.set(ValueLayout.JAVA_BYTE, cell + 8L, (byte) state);
        if (receiver) {
            cells.set(ValueLayout.JAVA_BYTE, cell + 9L + 1L, (byte) 255);
            cells.set(ValueLayout.JAVA_BYTE, cell + 9L + 5L, (byte) 255);
        }
    }

    /**
     * Component-wise rounded DDA steps can reach a diagonal source cell before
     * {@code step == ceil(distance)}. The source CONTENT cell is the endpoint, while a distinct
     * intermediate CONTENT cell must remain a conservative blocker.
     */
    private static void validateRoundedSourceEndpointExclusion(
            final MemorySegment device,
            final MTLCommandQueue queue
    ) {
        try (Arena arena = Arena.ofShared();
             GiDirectSourceGpuResources resources = GiDirectSourceGpuResources.create(
                     device, queue.nativeHandle(), 707L,
                     MetalNativeBridge::metallum_gi_direct_source_release_context_v1)) {
            require(resources != null, "G3 rounded-endpoint context creation failed");

            Packet open = diagonalStaticPacket(arena, 707L, 1L, false);
            GiDirectSourceGpuResources.Capture openCapture = encodeAndCapture(
                    resources, queue, open, 0, 2);
            int receiver = captureFaceCell(1, 2, 2);
            require(half(openCapture.directRgbaFloat16()[receiver]) > 0.25F
                            && openCapture.directRgbaFloat16()[receiver + 1] == 0
                            && openCapture.directRgbaFloat16()[receiver + 2] == 0
                            && openCapture.directRgbaFloat16()[receiver + 3] == 0,
                    "rounded diagonal endpoint self-occluded its static source");

            Packet blocked = diagonalStaticPacket(arena, 707L, 2L, true);
            GiDirectSourceGpuResources.Capture blockedCapture = encodeAndCapture(
                    resources, queue, blocked, 0, 2);
            require(isZeroCell(blockedCapture.directRgbaFloat16(), receiver),
                    "intermediate CONTENT stopped occluding the diagonal static source");
        }
    }

    private static void validateAcceptedFloorFaceVisibility(final MemorySegment device, final MTLCommandQueue queue) {
        try (Arena arena = Arena.ofShared();
             GiDirectSourceGpuResources resources = GiDirectSourceGpuResources.create(
                     device, queue.nativeHandle(), 1105L,
                     MetalNativeBridge::metallum_gi_direct_source_release_context_v1)) {
            require(resources != null, "face visibility context creation failed");
            Packet open = floorFacePacket(arena, 1L, 1, true, true);
            int target = captureFaceCell(3, 2, 2);
            var capture = encodeAndCapture(resources, queue, open, 0, 3);
            require(half(capture.directRgbaFloat16()[target]) > 0.2F
                            && capture.directRgbaFloat16()[target+1] == 0
                            && capture.directRgbaFloat16()[target+2] == 0,
                    "accepted +Y floor face was falsely occluded by its lower neighbor");
            long blockedEpoch = 2L;
            for (int state : new int[]{2, 0, 3}) {
                Packet blocked = floorFacePacket(arena, blockedEpoch++, state, true, true);
                var blockedCapture = encodeAndCapture(resources, queue, blocked, 0, 3);
                require(isZeroCell(blockedCapture.directRgbaFloat16(), target),
                        "CONTENT/UNKNOWN/FALLBACK blocker on the actual surface path stopped occluding: " + state);
            }
            Packet unsupported = floorFacePacket(arena, 5L, 1, false, true);
            require(isZeroCell(encodeAndCapture(resources, queue, unsupported, 0, 3).directRgbaFloat16(), target),
                    "absent accepted surface acquired analytic direct energy");
            Packet sourceOff = floorFacePacket(arena, 6L, 1, true, false);
            require(isZeroCell(encodeAndCapture(resources, queue, sourceOff, 0, 3).directRgbaFloat16(), target),
                    "source-off surface retained direct energy");
            Packet terminal = floorFacePacket(arena, 7L, 1, true, true);
            // Exact endpoint edge: source endpoint is allowed, the side cell touched is not.
            putFloat4(terminal.sources(), 0L, 4.0F, 3.5F, 3.0F, 8.0F);
            setFloorState(terminal, 4, 3, 2, 1);
            setFloorState(terminal, 4, 3, 3, 2);
            setFloorState(terminal, 3, 3, 2, 2);
            require(isZeroCell(encodeAndCapture(resources, queue, terminal, 0, 3).directRgbaFloat16(), target),
                    "terminal edge skipped an intervening side-cell blocker");
            Packet alternate = floorFacePacket(arena, 8L, 1, true, true);
            // +X and +Y tie; stable preferred +X is blocked later, accepted +Y is clear.
            alternate.cells().set(ValueLayout.JAVA_BYTE,
                    ((3 * 8L + 2) * 8L + 2) * GiDirectSourceGpuResources.CELL_BYTES + 10L, (byte)255);
            setFloorState(alternate, 3, 2, 3, 1);
            setFloorState(alternate, 4, 3, 2, 2);
            setFloorState(alternate, 4, 4, 2, 2);
            putFloat4(alternate.sources(), 0L, 4.5F, 4.5F, 2.5F, 8.0F);
            require(half(encodeAndCapture(resources, queue, alternate, 0, 3).directRgbaFloat16()[target]) > 0.2F,
                    "blocked preferred face hid a visible accepted secondary face");
            Packet self = floorFacePacket(arena, 9L, 1, false, true);
            putFloat4(self.sources(), 0L, 2.5F, 2.5F, 3.5F, 8.0F);
            require(isZeroCell(encodeAndCapture(resources, queue, self, 0, 3).directRgbaFloat16(), target),
                    "a self-source must not create face irradiance without accepted surface support");
            Packet invalid = floorFacePacket(arena, 10L, 1, true, true);
            invalid.header().set(LE_INT, 0L, 1);
            MTLCommandBuffer buffer = queue.makeCommandBuffer("G3 old cell protocol rejected");
            try {
                require(resources.encode(buffer.handle(), MemorySegment.NULL, invalid.batch()) == GiDirectSourceGpuResources.STATUS_INVALID,
                        "ABI1 cells were accepted by the ABI2 producer");
                invalid.header().set(LE_INT, 0L, GiDirectSourceGpuResources.ABI_VERSION);
                invalid.cells().set(ValueLayout.JAVA_BYTE, 15L, (byte) 0x40);
                require(resources.encode(buffer.handle(), MemorySegment.NULL, invalid.batch()) == GiDirectSourceGpuResources.STATUS_INVALID,
                        "invalid seventh face bit in escape mask was admitted");
            } finally { buffer.close(); }
        }
    }

    private static Packet floorFacePacket(final Arena arena, final long epoch, final int blockerState,
                                         final boolean supported, final boolean sourceEnabled) {
        Packet p = diagonalStaticPacket(arena, 1105L, epoch, false);
        p.cells().fill((byte) 0);
        p.header().set(LE_LONG, 40L, epoch);
        for (int z=0; z<8; z++) for (int y=0; y<8; y++) for (int x=0; x<8; x++) {
            long offset=((z*8L+y)*8L+x)*GiDirectSourceGpuResources.CELL_BYTES;
            boolean floor=y==2 && x>=2 && x<=4 && z>=2 && z<=3;
            p.cells().set(ValueLayout.JAVA_BYTE, offset+8L, (byte)(floor?2:1));
            if(floor) p.cells().set(ValueLayout.JAVA_BYTE, offset+12L, (byte)255);
        }
        long target=((3*8L+2)*8L+2)*GiDirectSourceGpuResources.CELL_BYTES;
        if(!supported) p.cells().set(ValueLayout.JAVA_BYTE, target+12L, (byte)0);
        long blocker=((3*8L+3)*8L+3)*GiDirectSourceGpuResources.CELL_BYTES;
        p.cells().set(ValueLayout.JAVA_BYTE, blocker+8L, (byte)blockerState);
        long endpoint=((2*8L+3)*8L+4)*GiDirectSourceGpuResources.CELL_BYTES;
        p.cells().set(ValueLayout.JAVA_BYTE, endpoint+8L, (byte)2);
        putFloat4(p.sources(), 0L, 4.5F,3.5F,2.5F,8.0F);
        if(sourceEnabled) return p;
        p.header().set(LE_INT,148L,0);p.bricks().set(LE_INT,20L,0);
        return new Packet(p.header(),p.bricks(),p.cells(),p.sources().asSlice(0,0),
                new GiDirectSourceGpuResources.PreparedBatch(p.header(),p.bricks(),p.cells(),p.sources().asSlice(0,0),1,0));
    }

    private static void setFloorState(final Packet packet, final int x, final int y, final int z,
                                      final int state) {
        packet.cells().set(ValueLayout.JAVA_BYTE,
                ((z * 8L + y) * 8L + x) * GiDirectSourceGpuResources.CELL_BYTES + 8L, (byte)state);
    }

    private static void validateField(
            final MemorySegment device,
            final MTLCommandQueue queue
    ) {
        try (Arena arena = Arena.ofShared();
             GiDirectSourceGpuResources resources = GiDirectSourceGpuResources.create(
                     device, queue.nativeHandle(), 101L,
                     MetalNativeBridge::metallum_gi_direct_source_release_context_v1)) {
            require(resources != null, "G3 context creation failed");
            GiDirectSourceGpuResources.Stats initial = resources.stats();
            require(!initial.ready() && !initial.buildInFlight()
                            && initial.worldGeneration() == 101L
                            && initial.persistentBytes() == 7_438_340L
                            && initial.stagingBytes() == 2_066_400L
                            && initial.readbackBytes() == 65_536L
                            && initial.accountedBytes() == 9_570_276L
                            && GiDirectSourceGpuResources.JAVA_PERSISTENT_PACKET_BYTES == 684_872L
                            && initial.fullVolumeRebuilds() == 0L,
                    "G3 initial lifecycle/budget differs");

            Packet zero = packet(arena, 101L, 1L, 1, false, false, false);
            GiDirectSourceGpuResources.Capture zeroCapture = encodeAndCapture(
                    resources, queue, zero, 0, 4);
            require(allZero(zeroCapture.directRgbaFloat16()), "zero source is not bit-exact zero");

            Packet redEmission = packet(arena, 101L, 2L, 1, false, true, false);
            GiDirectSourceGpuResources.Capture redCapture = encodeAndCapture(
                    resources, queue, redEmission, 0, 4);
            assertRedOnly(redCapture.directRgbaFloat16(), captureCell(4, 1));

            Packet redStatic = packet(arena, 101L, 3L, 1, false, false, true);
            GiDirectSourceGpuResources.Capture staticCapture = encodeAndCapture(
                    resources, queue, redStatic, 0, 4);
            assertRedOnly(staticCapture.directRgbaFloat16(), captureCell(4, 1));

            Packet sealed = packet(arena, 101L, 4L, 4, true, false, false);
            GiDirectSourceGpuResources.Capture sealedCapture = encodeAndCapture(
                    resources, queue, sealed, 0, 4);
            require(allZero(sealedCapture.directRgbaFloat16()),
                    "sealed field boundary admitted sky without an AIR aperture");

            Packet aperture = packet(arena, 101L, 5L, 4, false, false, false);
            GiDirectSourceGpuResources.Capture apertureCapture = encodeAndCapture(
                    resources, queue, aperture, 0, 4);
            int apertureCell = captureFaceCell(3, 4, 1);
            require(half(apertureCapture.directRgbaFloat16()[apertureCell]) > 0.9F
                            && half(apertureCapture.directRgbaFloat16()[apertureCell + 1]) > 0.9F
                            && half(apertureCapture.directRgbaFloat16()[apertureCell + 2]) > 0.9F,
                    "valid aperture did not admit sky");

            Packet repeated = packet(arena, 101L, 6L, 4, false, false, false);
            GiDirectSourceGpuResources.Capture repeatedCapture = encodeAndCapture(
                    resources, queue, repeated, 0, 4);
            require(Arrays.equals(
                            apertureCapture.directRgbaFloat16(), repeatedCapture.directRgbaFloat16()),
                    "unchanged world-space inputs changed the direct-field hash payload");

            Packet stale = packet(arena, 101L, 5L, 1, false, false, false);
            MTLCommandBuffer staleBuffer = queue.makeCommandBuffer("G3 stale validation");
            try {
                require(resources.encode(staleBuffer.handle(), MemorySegment.NULL, stale.batch())
                                == GiDirectSourceGpuResources.STATUS_STALE,
                        "stale G3 content epoch was admitted");
            } finally {
                staleBuffer.close();
            }

            require(resources.publishScheduler(new GiDirectDirtyQueue.Telemetry(
                            15L, 0L, 15L, 0L, 0, 0, 0L, 1L))
                            == GiDirectSourceGpuResources.STATUS_OK,
                    "G3 scheduler telemetry publication failed");
            GiDirectSourceGpuResources.Stats completed = resources.stats();
            require(completed.batches() == 6L && completed.dirtyBricks() == 15L
                            && completed.geometryApplyDispatches() == 15L
                            && completed.directInjectDispatches() == 15L
                            && completed.staleRejects() == 1L
                            && completed.fullVolumeRebuilds() == 1L,
                    "G3 bounded work counters differ");
        }
    }

    private static void validateBatchCapacity(
            final MemorySegment device,
            final MTLCommandQueue queue
    ) {
        try (Arena arena = Arena.ofShared();
             GiDirectSourceGpuResources resources = GiDirectSourceGpuResources.create(
                     device, queue.nativeHandle(), 606L,
                     MetalNativeBridge::metallum_gi_direct_source_release_context_v1)) {
            require(resources != null, "G3 batch-capacity context creation failed");
            Packet sixteen = packet(arena, 606L, 1L, 16, false, false, false);
            MTLCommandBuffer accepted = queue.makeCommandBuffer("G3 batch-16 validation");
            try {
                require(resources.encode(accepted.handle(), MemorySegment.NULL, sixteen.batch())
                                == GiDirectSourceGpuResources.STATUS_OK,
                        "G3 native packet cap rejected sixteen bricks");
                accepted.commit();
                require(resources.awaitReady(10_000L), "G3 sixteen-brick packet did not complete");
            } finally {
                accepted.close();
            }
            try {
                packet(arena, 606L, 2L, 17, false, false, false);
                throw new AssertionError("G3 Java packet cap admitted seventeen bricks");
            } catch (IllegalArgumentException expected) {
                // PreparedBatch fail-closes before any native call.
            }
            Packet malformedSeventeen = packet(arena, 606L, 2L, 16, false, false, false);
            malformedSeventeen.header().set(LE_INT, 144L, 17);
            MTLCommandBuffer rejected = queue.makeCommandBuffer("G3 batch-17 native validation");
            try {
                require(MetalNativeBridge.metallum_gi_direct_source_encode_dirty_v1(
                                resources.transportContextHandle(), rejected.handle(), MemorySegment.NULL,
                                malformedSeventeen.header(), malformedSeventeen.bricks(),
                                malformedSeventeen.cells(), malformedSeventeen.sources())
                                == GiDirectSourceGpuResources.STATUS_INVALID,
                        "G3 native packet cap admitted seventeen bricks");
            } finally {
                rejected.close();
            }
        }
    }

    private static void validateWrongThread(
            final MemorySegment device,
            final MTLCommandQueue queue
    ) throws Exception {
        try (Arena arena = Arena.ofShared()) {
            MemorySegment context = MetalNativeBridge.metallum_gi_direct_source_create_context_v1(
                    device, queue.nativeHandle(), 202L);
            require(!MetalNativeBridge.isNullHandle(context), "G3 wrong-thread context creation failed");
            Packet packet = packet(arena, 202L, 1L, 1, false, false, false);
            MTLCommandBuffer commandBuffer = queue.makeCommandBuffer("G3 wrong-thread validation");
            AtomicInteger status = new AtomicInteger();
            Thread thread = new Thread(() -> status.set(
                    MetalNativeBridge.metallum_gi_direct_source_encode_dirty_v1(
                            context, commandBuffer.handle(), MemorySegment.NULL,
                            packet.header(), packet.bricks(), packet.cells(), packet.sources())
            ), "g3-wrong-thread");
            thread.start();
            thread.join();
            require(status.get() == GiDirectSourceGpuResources.STATUS_WRONG_THREAD,
                    "G3 wrong-thread encode was admitted");
            commandBuffer.close();
            MetalNativeBridge.metallum_gi_direct_source_release_context_v1(context);
        }
    }

    private static void validateMetadataOnlyRelabel(
            final MemorySegment device,
            final MTLCommandQueue queue
    ) {
        try (Arena arena = Arena.ofShared();
             GiDirectSourceGpuResources resources = GiDirectSourceGpuResources.create(
                     device, queue.nativeHandle(), 404L,
                     MetalNativeBridge::metallum_gi_direct_source_release_context_v1)) {
            require(resources != null, "G3 relabel context creation failed");
            Packet initial = packet(arena, 404L, 1L, 1, false, true, false);
            MTLCommandBuffer commandBuffer = queue.makeCommandBuffer("G3 relabel seed");
            try {
                require(resources.encode(
                                commandBuffer.handle(), MemorySegment.NULL, initial.batch())
                                == GiDirectSourceGpuResources.STATUS_OK,
                        "G3 relabel seed encode failed");
                commandBuffer.commit();
                require(resources.awaitReady(10_000L), "G3 relabel seed did not complete");
            } finally {
                commandBuffer.close();
            }

            GiDirectSourceGpuResources.Stats before = resources.stats();
            GiDirectSourceEpoch adopted = metadataEpoch(404L, 2L, 2L);
            require(resources.relabelMetadataOnly(
                            adopted, zeroEnvironment(), new int[9])
                            == GiDirectSourceGpuResources.STATUS_OK,
                    "ready G3 field rejected compatible metadata-only relabel");
            GiDirectSourceGpuResources.Stats after = resources.stats();
            require(resources.fieldMatches(adopted)
                            && after.ready() && !after.buildInFlight()
                            && after.contentGeneration() == 2L
                            && after.staticSourceEpoch() == 2L,
                    "G3 relabel did not publish the adopted native identity");
            require(after.batches() == before.batches()
                            && after.dirtyBricks() == before.dirtyBricks()
                            && after.geometryApplyDispatches() == before.geometryApplyDispatches()
                            && after.directInjectDispatches() == before.directInjectDispatches()
                            && after.persistentBytes() == before.persistentBytes()
                            && after.stagingBytes() == before.stagingBytes()
                            && after.readbackBytes() == before.readbackBytes(),
                    "G3 metadata-only relabel changed resources or dispatch counters");
            GiDirectSourceGpuResources.Capture capture = resources.captureSliceOnce(0, 4);
            require(capture != null, "G3 relabel-preserved field capture failed");
            assertRedOnly(capture.directRgbaFloat16(), captureCell(4, 1));

            GiDirectSourceEpoch stale = metadataEpoch(404L, 1L, 2L);
            require(resources.relabelMetadataOnly(stale, zeroEnvironment(), new int[9])
                            == GiDirectSourceGpuResources.STATUS_STALE,
                    "G3 relabel admitted regressed content identity");
            require(resources.fieldMatches(adopted),
                    "stale G3 relabel changed the adopted native identity");
        }
    }

    private static void validateMetadataOnlyRelabelBusyRetry(
            final MemorySegment device,
            final MTLCommandQueue queue
    ) {
        try (Arena arena = Arena.ofShared();
             GiDirectSourceGpuResources resources = GiDirectSourceGpuResources.create(
                     device, queue.nativeHandle(), 505L,
                     MetalNativeBridge::metallum_gi_direct_source_release_context_v1)) {
            require(resources != null, "G3 busy-retry context creation failed");
            Packet seed = packet(arena, 505L, 1L, 1, false, false, false);
            MTLCommandBuffer seedBuffer = queue.makeCommandBuffer("G3 busy-retry seed");
            try {
                require(resources.encode(seedBuffer.handle(), MemorySegment.NULL, seed.batch())
                                == GiDirectSourceGpuResources.STATUS_OK,
                        "G3 busy-retry seed encode failed");
                seedBuffer.commit();
                require(resources.awaitReady(10_000L), "G3 busy-retry seed did not complete");
            } finally {
                seedBuffer.close();
            }

            GiDirectSourceGpuResources.Stats before = resources.stats();
            Packet inFlight = packet(arena, 505L, 2L, 1, false, false, false);
            MTLCommandBuffer inFlightBuffer = queue.makeCommandBuffer("G3 relabel busy retry");
            GiDirectSourceEpoch adopted = metadataEpoch(505L, 3L, 2L);
            try {
                require(resources.encode(
                                inFlightBuffer.handle(), MemorySegment.NULL, inFlight.batch())
                                == GiDirectSourceGpuResources.STATUS_OK,
                        "G3 busy-retry in-flight encode failed");
                require(resources.relabelMetadataOnly(
                                adopted, zeroEnvironment(), new int[9])
                                == GiDirectSourceGpuResources.STATUS_BUSY,
                        "G3 metadata relabel did not return BUSY for an in-flight writer");
                inFlightBuffer.commit();
                require(resources.awaitReady(10_000L),
                        "G3 busy-retry in-flight encode did not complete");
            } finally {
                inFlightBuffer.close();
            }
            require(resources.relabelMetadataOnly(
                            adopted, zeroEnvironment(), new int[9])
                            == GiDirectSourceGpuResources.STATUS_OK,
                    "G3 metadata relabel did not succeed after BUSY retirement");
            GiDirectSourceGpuResources.Stats after = resources.stats();
            require(resources.fieldMatches(adopted)
                            && after.batches() == before.batches() + 1L
                            && after.dirtyBricks() == before.dirtyBricks() + 1L
                            && after.geometryApplyDispatches()
                            == before.geometryApplyDispatches() + 1L
                            && after.directInjectDispatches()
                            == before.directInjectDispatches() + 1L
                            && after.busyRejects() == before.busyRejects() + 1L,
                    "G3 BUSY retry changed relabel/dispatch accounting");
        }
    }

    private static void validateReleaseWhileInFlight(
            final MemorySegment device,
            final MTLCommandQueue queue
    ) {
        try (Arena arena = Arena.ofShared()) {
            MemorySegment context = MetalNativeBridge.metallum_gi_direct_source_create_context_v1(
                    device, queue.nativeHandle(), 303L);
            require(!MetalNativeBridge.isNullHandle(context), "G3 in-flight context creation failed");
            Packet packet = packet(arena, 303L, 1L, 1, false, true, false);
            MTLCommandBuffer commandBuffer = queue.makeCommandBuffer("G3 release validation");
            require(MetalNativeBridge.metallum_gi_direct_source_encode_dirty_v1(
                            context, commandBuffer.handle(), MemorySegment.NULL,
                            packet.header(), packet.bricks(), packet.cells(), packet.sources())
                            == GiDirectSourceGpuResources.STATUS_OK,
                    "G3 in-flight encode failed");
            MemorySegment semaphore = MetalNativeBridge.metallum_create_semaphore();
            require(!MetalNativeBridge.isNullHandle(semaphore), "G3 completion semaphore creation failed");
            commandBuffer.commitWithSignal(semaphore);
            MetalNativeBridge.metallum_gi_direct_source_release_context_v1(context);
            require(MetalNativeBridge.metallum_semaphore_wait(semaphore, 10_000L) == 0,
                    "G3 released in-flight command did not complete");
            MetalNativeBridge.metallum_release_object(semaphore);
            commandBuffer.close();
        }
    }

    private static GiDirectSourceGpuResources.Capture encodeAndCapture(
            final GiDirectSourceGpuResources resources,
            final MTLCommandQueue queue,
            final Packet packet,
            final int cascade,
            final int slice
    ) {
        MTLCommandBuffer commandBuffer = queue.makeCommandBuffer("G3 validation");
        try {
            require(resources.encode(commandBuffer.handle(), MemorySegment.NULL, packet.batch())
                            == GiDirectSourceGpuResources.STATUS_OK,
                    "G3 bounded batch encode failed");
            commandBuffer.commit();
            require(resources.awaitReady(10_000L), "G3 bounded batch did not complete");
        } finally {
            commandBuffer.close();
        }
        GiDirectSourceGpuResources.Capture capture = resources.captureSliceOnce(cascade, slice);
        require(capture != null, "G3 diagnostic capture failed");
        return capture;
    }

    private static Packet packet(
            final Arena arena,
            final long world,
            final long content,
            final int brickCount,
            final boolean sealed,
            final boolean redEmission,
            final boolean redStatic
    ) {
        MemorySegment header = arena.allocate(GiDirectSourceGpuResources.HEADER_BYTES, Long.BYTES);
        MemorySegment bricks = arena.allocate(
                (long) brickCount * GiDirectSourceGpuResources.BRICK_BYTES, Long.BYTES);
        MemorySegment cells = arena.allocate(
                (long) brickCount * GiDirectSourceLayout.BRICK_EDGE_CELLS
                        * GiDirectSourceLayout.BRICK_EDGE_CELLS
                        * GiDirectSourceLayout.BRICK_EDGE_CELLS
                        * GiDirectSourceGpuResources.CELL_BYTES,
                Long.BYTES
        );
        int sourceCount = redStatic ? 1 : 0;
        MemorySegment sources = arena.allocate(
                Math.max(1L, (long) sourceCount * GiDirectSourceGpuResources.SOURCE_BYTES),
                Long.BYTES
        ).asSlice(0L, (long) sourceCount * GiDirectSourceGpuResources.SOURCE_BYTES);
        header.fill((byte) 0);
        bricks.fill((byte) 0);
        cells.fill((byte) 0);
        header.set(LE_INT, 0L, GiDirectSourceGpuResources.ABI_VERSION);
        header.set(LE_INT, 4L, GiDirectSourceGpuResources.HEADER_BYTES);
        header.set(LE_LONG, 8L, world);
        header.set(LE_LONG, 16L, 1L);
        header.set(LE_LONG, 24L, 1L);
        header.set(LE_LONG, 32L, content);
        header.set(LE_LONG, 40L, 1L);
        header.set(LE_LONG, 48L, 1L);
        if (brickCount == 4) {
            putFloat4(header, 128L, 1.0F, 1.0F, 1.0F, 1.0F);
        }
        header.set(LE_INT, 144L, brickCount);
        header.set(LE_INT, 148L, sourceCount);

        for (int brick = 0; brick < brickCount; brick++) {
            long brickOffset = (long) brick * GiDirectSourceGpuResources.BRICK_BYTES;
            bricks.set(LE_INT, brickOffset, 0);
            bricks.set(LE_INT, brickOffset + 4L, 0);
            bricks.set(LE_INT, brickOffset + 8L, brickCount == 4 ? brick : 0);
            bricks.set(LE_INT, brickOffset + 12L, 0);
            bricks.set(LE_INT, brickOffset + 16L, 0);
            bricks.set(LE_INT, brickOffset + 20L, brick == 0 ? sourceCount : 0);
            bricks.set(LE_LONG, brickOffset + 24L, content + brick);
            for (int localZ = 0; localZ < 8; localZ++) {
                for (int localY = 0; localY < 8; localY++) {
                    for (int localX = 0; localX < 8; localX++) {
                        int globalY = brick * 8 + localY;
                        int state;
                        if (brickCount == 4) {
                            boolean aperture = localX == 4 && localZ == 4 && globalY >= 2;
                            state = !sealed && aperture ? 1 : 2;
                        } else {
                            state = localX == 4 && localY == 1 && localZ == 4 ? 2 : 1;
                        }
                        long cellOffset = ((long) brick * 512L
                                + (localZ * 8L + localY) * 8L + localX)
                                * GiDirectSourceGpuResources.CELL_BYTES;
                        cells.set(ValueLayout.JAVA_BYTE, cellOffset + 8L, (byte) state);
                        if (state == 2) for (int face = 0; face < 6; face++)
                            cells.set(ValueLayout.JAVA_BYTE, cellOffset + 9L + face, (byte) 255);
                    }
                }
            }
        }
        if (redEmission) {
            long target = ((4L * 8L + 1L) * 8L + 4L)
                    * GiDirectSourceGpuResources.CELL_BYTES;
            cells.set(LE_SHORT, target, Float.floatToFloat16(1.0F));
            cells.set(LE_SHORT, target + 6L, Float.floatToFloat16(1.0F));
        }
        if (redStatic) {
            // C0 is one block per cell, so this source belongs to the tested (4,1,4) cell.
            putFloat4(sources, 0L, 4.5F, 1.5F, 4.5F, 8.0F);
            putFloat4(sources, 16L, 1.0F, 0.0F, 0.0F, 1.0F);
        }
        GiDirectSourceGpuResources.PreparedBatch batch = new GiDirectSourceGpuResources.PreparedBatch(
                header, bricks, cells, sources, brickCount, sourceCount);
        return new Packet(header, bricks, cells, sources, batch);
    }

    private static Packet diagonalStaticPacket(
            final Arena arena,
            final long world,
            final long content,
            final boolean blocked
    ) {
        MemorySegment header = arena.allocate(GiDirectSourceGpuResources.HEADER_BYTES, Long.BYTES);
        MemorySegment bricks = arena.allocate(GiDirectSourceGpuResources.BRICK_BYTES, Long.BYTES);
        MemorySegment cells = arena.allocate(
                512L * GiDirectSourceGpuResources.CELL_BYTES, Long.BYTES);
        MemorySegment sources = arena.allocate(GiDirectSourceGpuResources.SOURCE_BYTES, Long.BYTES);
        header.fill((byte) 0);
        bricks.fill((byte) 0);
        cells.fill((byte) 0);
        sources.fill((byte) 0);

        header.set(LE_INT, 0L, GiDirectSourceGpuResources.ABI_VERSION);
        header.set(LE_INT, 4L, GiDirectSourceGpuResources.HEADER_BYTES);
        header.set(LE_LONG, 8L, world);
        header.set(LE_LONG, 16L, 1L);
        header.set(LE_LONG, 24L, 1L);
        header.set(LE_LONG, 32L, content);
        header.set(LE_LONG, 40L, 1L);
        header.set(LE_LONG, 48L, 1L);
        header.set(LE_INT, 144L, 1);
        header.set(LE_INT, 148L, 1);

        bricks.set(LE_INT, 0L, 0);
        bricks.set(LE_INT, 4L, 0);
        bricks.set(LE_INT, 8L, 0);
        bricks.set(LE_INT, 12L, 0);
        bricks.set(LE_INT, 16L, 0);
        bricks.set(LE_INT, 20L, 1);
        bricks.set(LE_LONG, 24L, content);

        for (int z = 0; z < 8; z++) {
            for (int y = 0; y < 8; y++) {
                for (int x = 0; x < 8; x++) {
                    boolean contentCell = x == 2 && y == 2 && z == 2
                            || x == 4 && y == 4 && z == 4
                            || blocked && x == 3 && y == 3 && z == 3;
                    long cellOffset = ((z * 8L + y) * 8L + x)
                            * GiDirectSourceGpuResources.CELL_BYTES;
                    cells.set(ValueLayout.JAVA_BYTE, cellOffset + 8L,
                            (byte) (contentCell ? 2 : 1));
                    if (contentCell) for (int face = 0; face < 6; face++)
                        cells.set(ValueLayout.JAVA_BYTE, cellOffset + 9L + face, (byte) 255);
                }
            }
        }
        putFloat4(sources, 0L, 4.5F, 4.5F, 4.5F, 8.0F);
        putFloat4(sources, 16L, 1.0F, 0.0F, 0.0F, 1.0F);

        GiDirectSourceGpuResources.PreparedBatch batch =
                new GiDirectSourceGpuResources.PreparedBatch(
                        header, bricks, cells, sources, 1, 1);
        return new Packet(header, bricks, cells, sources, batch);
    }

    private static GiDirectSourceEpoch metadataEpoch(
            final long world,
            final long content,
            final long staticSources
    ) {
        return new GiDirectSourceEpoch(
                world, 1L, 1L, 1L, 1L, content,
                new LightWorldToken(1L, "minecraft:overworld"), staticSources, 1L
        );
    }

    private static GiEnvironmentSource zeroEnvironment() {
        return new GiEnvironmentSource(
                1L, 0.0F, 0.0F, 0.0F,
                0.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F
        );
    }

    private static int captureFaceCell(final int face, final int x, final int y) {
        return face * 32 * 32 * 4 + captureCell(x, y);
    }

    private static int captureCell(final int x, final int y) {
        return (y * 32 + x) * 4;
    }

    private static boolean allZero(final short[] values) {
        for (short value : values) {
            if (value != 0) return false;
        }
        return true;
    }

    private static boolean isZeroCell(final short[] values, final int base) {
        return values[base] == 0 && values[base + 1] == 0
                && values[base + 2] == 0 && values[base + 3] == 0;
    }

    private static void assertRedOnly(final short[] values, final int base) {
        require(half(values[base]) > 0.9F, "red source produced no red energy");
        require(values[base + 1] == 0 && values[base + 2] == 0,
                "red source leaked into green/blue");
        require(values[base + 3] == 0, "face irradiance reserved alpha must remain zero");
    }

    private static float half(final short value) {
        return Float.float16ToFloat(value);
    }

    private static void putFloat4(
            final MemorySegment segment,
            final long offset,
            final float x, final float y, final float z, final float w
    ) {
        segment.set(LE_FLOAT, offset, x);
        segment.set(LE_FLOAT, offset + 4L, y);
        segment.set(LE_FLOAT, offset + 8L, z);
        segment.set(LE_FLOAT, offset + 12L, w);
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) throw new AssertionError(message);
    }

    private record Packet(
            MemorySegment header,
            MemorySegment bricks,
            MemorySegment cells,
            MemorySegment sources,
            GiDirectSourceGpuResources.PreparedBatch batch
    ) {
    }
}
