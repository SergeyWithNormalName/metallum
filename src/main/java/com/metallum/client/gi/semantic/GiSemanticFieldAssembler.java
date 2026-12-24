package com.metallum.client.gi.semantic;

import com.metallum.client.gi.field.GiFieldLayout;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

/** Render-thread-owned bounded placement of accepted sections into the complete 3x32^3 CPU field. */
public final class GiSemanticFieldAssembler {
    public static final int MAX_RESIDENT_SECTION_TAGS = 17 * 17 * 17;

    private static final ValueLayout.OfShort LE_SHORT_UNALIGNED =
            ValueLayout.JAVA_SHORT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN);

    public enum ApplyResult { ACCEPTED, STALE, OUTSIDE, CAPACITY }

    private final Thread ownerThread;
    private GiSemanticWorldToken world;
    private GiSemanticPalette palette;
    private volatile long clipmapGeneration = 1L;
    private long contentGeneration = 1L;
    private final int[] origins = new int[GiFieldLayout.CASCADE_COUNT * 3];
    private final short[] albedoRgb = new short[GiSemanticFieldSnapshot.TOTAL_CELLS * 3];
    private final short[] emission = new short[GiSemanticFieldSnapshot.TOTAL_CELLS * 4];
    private final byte[] occupancy = new byte[GiSemanticFieldSnapshot.TOTAL_CELLS];
    private final byte[] medium = new byte[GiSemanticFieldSnapshot.TOTAL_CELLS];
    private final byte[] validity = new byte[GiSemanticFieldSnapshot.TOTAL_CELLS];
    private final byte[] provenance = new byte[GiSemanticFieldSnapshot.TOTAL_CELLS];
    private final byte[] faces = new byte[GiSemanticFieldSnapshot.TOTAL_CELLS * 6];
    private final byte[] coverage = new byte[GiSemanticFieldSnapshot.TOTAL_CELLS];
    private final short[] materialIds = new short[GiSemanticFieldSnapshot.TOTAL_CELLS];
    private final long[] contentGenerations = new long[GiSemanticFieldSnapshot.TOTAL_CELLS];
    private final long[] directBrickRevisions = new long[GiSemanticDirectFieldView.BRICK_COUNT];
    private final long[] geometryBrickRevisions = new long[GiSemanticDirectFieldView.BRICK_COUNT];
    // Stable physical-geometry mutation generations are separate from local-grid revisions.
    // Scroll copy/clear updates geometryBrickRevisions for G3 packets but not these counters.
    private final long[] geometryMutationGenerations = {1L, 1L, 1L};
    private long nextDirectRevision;
    private long nextGeometryRevision;
    private final long[][] fineOccupancy = {new long[0],
            new long[GiCoarseTopology.CELL_COUNT], new long[GiCoarseTopology.CELL_COUNT * 8]};
    private final byte[] emissionEscapeMasks = new byte[GiSemanticFieldSnapshot.TOTAL_CELLS];
    private final Map<Long, ResidentTag> residentTags = new HashMap<>();

    public GiSemanticFieldAssembler(
            final GiSemanticWorldToken world,
            final GiSemanticPalette palette,
            final int cameraBlockX,
            final int cameraBlockY,
            final int cameraBlockZ
    ) {
        this.ownerThread = Thread.currentThread();
        this.world = requireMatchingPalette(world, palette);
        this.palette = palette;
        setOrigins(cameraBlockX, cameraBlockY, cameraBlockZ);
        clearTruth(false);
    }

    public long clipmapGeneration() {
        return this.clipmapGeneration;
    }

    public boolean containsSection(final long sectionKey) {
        assertOwnerThread();
        return intersectsAnyCascade(sectionKey);
    }

    public GiSemanticWorldToken world() {
        assertOwnerThread();
        return this.world;
    }

    public GiSemanticPalette palette() {
        assertOwnerThread();
        return this.palette;
    }

    public int[] origins() {
        assertOwnerThread();
        return this.origins.clone();
    }

    /** Cell-aligned origin changes preserve exact overlap and invalidate only newly exposed slabs. */
    public boolean updateCamera(final int blockX, final int blockY, final int blockZ) {
        return updateCamera(blockX, blockY, blockZ, false);
    }

    boolean updateCamera(final int blockX, final int blockY, final int blockZ,
                         final boolean retainCenteredGrids) {
        assertOwnerThread();
        int[] next = centeredOrigins(blockX, blockY, blockZ);
        if (retainCenteredGrids) {
            for (int cascade = 0; cascade < GiFieldLayout.CASCADE_COUNT; cascade++) {
                int offset = cascade * 3;
                int halfSpan = GiFieldLayout.spanBlocks(cascade) / 2;
                int margin = halfSpan / 2;
                if (Math.abs((long) blockX - this.origins[offset] - halfSpan) < margin
                        && Math.abs((long) blockY - this.origins[offset + 1] - halfSpan) < margin
                        && Math.abs((long) blockZ - this.origins[offset + 2] - halfSpan) < margin) {
                    // Finish updating the existing grid while the camera is inside its middle
                    // half. Snapping at every cell boundary repeatedly restarts source work.
                    System.arraycopy(this.origins, offset, next, offset, 3);
                }
            }
        }
        if (Arrays.equals(next, this.origins)) {
            return false;
        }
        for (int cascade = 0; cascade < GiFieldLayout.CASCADE_COUNT; cascade++) {
            int originIndex = cascade * 3;
            int cellSize = GiFieldLayout.cellSizeBlocks(cascade);
            long deltaBlockX = (long) next[originIndex] - this.origins[originIndex];
            long deltaBlockY = (long) next[originIndex + 1] - this.origins[originIndex + 1];
            long deltaBlockZ = (long) next[originIndex + 2] - this.origins[originIndex + 2];
            if (deltaBlockX == 0L && deltaBlockY == 0L && deltaBlockZ == 0L) continue;
            if (deltaBlockX % cellSize != 0L || deltaBlockY % cellSize != 0L
                    || deltaBlockZ % cellSize != 0L) {
                throw new IllegalStateException("G2 field origin lost cell alignment");
            }
            long deltaCellX = deltaBlockX / cellSize;
            long deltaCellY = deltaBlockY / cellSize;
            long deltaCellZ = deltaBlockZ / cellSize;
            if (Math.abs(deltaCellX) >= GiFieldLayout.CELLS_PER_AXIS
                    || Math.abs(deltaCellY) >= GiFieldLayout.CELLS_PER_AXIS
                    || Math.abs(deltaCellZ) >= GiFieldLayout.CELLS_PER_AXIS) {
                clearCascade(cascade);
            } else {
                scrollCascade(cascade, (int) deltaCellX, (int) deltaCellY, (int) deltaCellZ);
            }
        }
        this.clipmapGeneration = Math.incrementExact(this.clipmapGeneration);
        int oldNearX = this.origins[0];
        int oldNearY = this.origins[1];
        int oldNearZ = this.origins[2];
        System.arraycopy(next, 0, this.origins, 0, next.length);
        this.residentTags.entrySet().removeIf(entry -> {
            if (!intersectsAnyCascade(entry.getKey())) return true;
            // Digest equality proves immutable section truth, not its placement in a changed grid.
            // Newly exposed cells were cleared above; the next accepted rebuild must redeposit them.
            entry.getValue().placementCurrent = false;
            if (hasNewNearCells(entry.getKey(), oldNearX, oldNearY, oldNearZ)) {
                entry.getValue().nearPlacementCurrent = false;
            }
            return false;
        });
        this.contentGeneration = Math.incrementExact(this.contentGeneration);
        return true;
    }

    public void reset(
            final GiSemanticWorldToken nextWorld,
            final GiSemanticPalette nextPalette,
            final int cameraBlockX,
            final int cameraBlockY,
            final int cameraBlockZ
    ) {
        assertOwnerThread();
        this.world = requireMatchingPalette(nextWorld, nextPalette);
        this.palette = nextPalette;
        this.clipmapGeneration = Math.incrementExact(this.clipmapGeneration);
        setOrigins(cameraBlockX, cameraBlockY, cameraBlockZ);
        clearTruth(true);
    }

    public ApplyResult apply(final GiSemanticSectionTask task, final GiSemanticSectionSnapshot snapshot) {
        assertOwnerThread();
        if (!this.world.equals(task.world()) || task.clipmapGeneration() != this.clipmapGeneration
                || task.paletteGeneration() != this.palette.generation()) {
            return ApplyResult.STALE;
        }
        if (!intersectsAnyCascade(task.sectionKey())) {
            return ApplyResult.OUTSIDE;
        }
        ResidentTag prior = this.residentTags.get(task.sectionKey());
        if (prior == null && this.residentTags.size() >= MAX_RESIDENT_SECTION_TAGS) {
            return ApplyResult.CAPACITY;
        }
        boolean sameWorldSectionTruth = prior != null
                && prior.snapshotDigest().equals(snapshot.digest());
        if (prior != null && prior.placementCurrent && sameWorldSectionTruth) {
            this.residentTags.put(task.sectionKey(), new ResidentTag(
                    task.ownerToken(), snapshot.digest()
            ));
            return ApplyResult.ACCEPTED;
        }
        // Replacing a scroll-cleared placement with the same accepted section is relocation,
        // not a new physical geometry mutation. Keep G3's local revisions, while G6's semantic
        // mutation generation remains stable for the unchanged world section.
        deposit(task.sectionKey(), task.revision(), snapshot, !sameWorldSectionTruth);
        this.residentTags.put(task.sectionKey(), new ResidentTag(
                task.ownerToken(), snapshot.digest()
        ));
        this.contentGeneration = Math.incrementExact(this.contentGeneration);
        return ApplyResult.ACCEPTED;
    }

    public boolean removeIfOwner(final long sectionKey, final long ownerToken) {
        assertOwnerThread();
        ResidentTag resident = this.residentTags.get(sectionKey);
        if (resident == null || resident.ownerToken != ownerToken) {
            return false;
        }
        clearSection(sectionKey);
        this.residentTags.remove(sectionKey);
        this.contentGeneration = Math.incrementExact(this.contentGeneration);
        return true;
    }

    public long currentOwner(final long sectionKey) {
        assertOwnerThread();
        ResidentTag resident = this.residentTags.get(sectionKey);
        return resident == null ? 0L : resident.ownerToken;
    }

    /** Metadata-only admission for bounded recapture of already-built camera-local sections. */
    boolean needsNearRecapture(final long sectionKey) {
        assertOwnerThread();
        if (!intersectsNear(sectionKey)) return false;
        ResidentTag tag = this.residentTags.get(sectionKey);
        return tag == null || !tag.nearPlacementCurrent;
    }

    private boolean intersectsNear(final long key) {
        long x = (long) GiSemanticCoordinates.sectionX(key) * 16L;
        long y = (long) GiSemanticCoordinates.sectionY(key) * 16L;
        long z = (long) GiSemanticCoordinates.sectionZ(key) * 16L;
        return x < (long) this.origins[0] + 32L && x + 16L > this.origins[0]
                && y < (long) this.origins[1] + 32L && y + 16L > this.origins[1]
                && z < (long) this.origins[2] + 32L && z + 16L > this.origins[2];
    }

    private boolean hasNewNearCells(final long key, final int oldX, final int oldY, final int oldZ) {
        if (!intersectsNear(key)) return false;
        long x = (long) GiSemanticCoordinates.sectionX(key) * 16L;
        long y = (long) GiSemanticCoordinates.sectionY(key) * 16L;
        long z = (long) GiSemanticCoordinates.sectionZ(key) * 16L;
        return Math.max(x, this.origins[0]) < oldX
                || Math.min(x + 16L, (long) this.origins[0] + 32L) > (long) oldX + 32L
                || Math.max(y, this.origins[1]) < oldY
                || Math.min(y + 16L, (long) this.origins[1] + 32L) > (long) oldY + 32L
                || Math.max(z, this.origins[2]) < oldZ
                || Math.min(z + 16L, (long) this.origins[2] + 32L) > (long) oldZ + 32L;
    }

    public int residentSections() {
        assertOwnerThread();
        return this.residentTags.size();
    }

    long contentGeneration() {
        assertOwnerThread();
        return this.contentGeneration;
    }

    int originComponent(final int index) {
        assertOwnerThread();
        if (index < 0 || index >= this.origins.length) {
            throw new IndexOutOfBoundsException("G2 origin component is outside the field");
        }
        return this.origins[index];
    }

    long directBrickContentStamp(final int brickId) {
        assertOwnerThread();
        GiSemanticDirectFieldView.requireBrickId(brickId);
        return this.directBrickRevisions[brickId];
    }

    long directBrickGeometryStamp(final int brickId) {
        assertOwnerThread();
        GiSemanticDirectFieldView.requireBrickId(brickId);
        return this.geometryBrickRevisions[brickId];
    }

    long geometryMutationGeneration(final int cascade) {
        assertOwnerThread();
        if (cascade < 0 || cascade >= GiFieldLayout.CASCADE_COUNT) {
            throw new IndexOutOfBoundsException("Invalid G2 geometry mutation cascade: " + cascade);
        }
        return this.geometryMutationGenerations[cascade];
    }

    void copyFineSourceCell(final int cascade, final int worldX, final int worldY, final int worldZ,
                            final MemorySegment destination, final long offset) {
        assertOwnerThread();
        if (cascade < 0 || cascade >= GiFieldLayout.CASCADE_COUNT) {
            throw new IllegalArgumentException("G3 fine source cascade is outside the field");
        }
        destination.asSlice(offset, 80L).fill((byte) 0);
        if (cascade == 0) return;
        int edge = GiFieldLayout.cellSizeBlocks(cascade), origin = cascade * 3;
        int x = Math.floorDiv(worldX - this.origins[origin], edge);
        int y = Math.floorDiv(worldY - this.origins[origin + 1], edge);
        int z = Math.floorDiv(worldZ - this.origins[origin + 2], edge);
        if (x < 0 || y < 0 || z < 0 || x >= 32 || y >= 32 || z >= 32) return;
        int local = GiFieldLayout.cellIndex(x, y, z, 32);
        int count = cascade == 1 ? 1 : 8;
        for (int word = 0; word < count; word++) {
            destination.set(ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN), offset + word * 8L,
                    this.fineOccupancy[cascade][local * count + word]);
        }
        destination.set(ValueLayout.JAVA_INT_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN), offset + 64L,
                Byte.toUnsignedInt(this.validity[cascade * GiCoarseTopology.CELL_COUNT + local]));
    }

    long copyDirectBrick(
            final int brickId,
            final MemorySegment destination,
            final long destinationOffset,
            final int cellStride
    ) {
        assertOwnerThread();
        GiSemanticDirectFieldView.requireBrickId(brickId);
        if (destination == null || destinationOffset < 0L
                || cellStride < GiSemanticDirectFieldView.CELL_BYTES
                || destinationOffset + (long) GiSemanticDirectFieldView.CELLS_PER_BRICK * cellStride
                > destination.byteSize()) {
            throw new IllegalArgumentException("G3 direct-source brick destination is too small");
        }
        int cascade = brickId / GiSemanticDirectFieldView.BRICKS_PER_CASCADE;
        int localBrick = brickId % GiSemanticDirectFieldView.BRICKS_PER_CASCADE;
        int brickX = localBrick % GiSemanticDirectFieldView.BRICKS_PER_AXIS;
        int brickY = (localBrick / GiSemanticDirectFieldView.BRICKS_PER_AXIS)
                % GiSemanticDirectFieldView.BRICKS_PER_AXIS;
        int brickZ = localBrick / (GiSemanticDirectFieldView.BRICKS_PER_AXIS
                * GiSemanticDirectFieldView.BRICKS_PER_AXIS);
        int startX = brickX * GiSemanticDirectFieldView.BRICK_EDGE;
        int startY = brickY * GiSemanticDirectFieldView.BRICK_EDGE;
        int startZ = brickZ * GiSemanticDirectFieldView.BRICK_EDGE;
        int cascadeOffset = cascade * GiFieldLayout.CELLS_PER_CASCADE;
        int ordinal = 0;
        long stamp = 0L;
        for (int z = 0; z < GiSemanticDirectFieldView.BRICK_EDGE; z++) {
            for (int y = 0; y < GiSemanticDirectFieldView.BRICK_EDGE; y++) {
                for (int x = 0; x < GiSemanticDirectFieldView.BRICK_EDGE; x++) {
                    int cell = cascadeOffset + GiFieldLayout.cellIndex(
                            startX + x, startY + y, startZ + z,
                            GiFieldLayout.CELLS_PER_AXIS
                    );
                    long offset = destinationOffset + (long) ordinal * cellStride;
                    destination.asSlice(offset, cellStride).fill((byte) 0);
                    destination.set(ValueLayout.JAVA_BYTE, offset + 15L, this.emissionEscapeMasks[cell]);
                    if (cascade != 0) {
                        int wordsPerCell = cascade == 1 ? 1 : 8;
                        int fineBase = (cell % GiCoarseTopology.CELL_COUNT) * wordsPerCell;
                        for (int word = 0; word < wordsPerCell; word++) {
                            destination.set(ValueLayout.JAVA_LONG_UNALIGNED.withOrder(ByteOrder.LITTLE_ENDIAN),
                                    offset + 16L + word * 8L, this.fineOccupancy[cascade][fineBase + word]);
                        }
                    }
                    int emissionBase = cell * 4;
                    for (int channel = 0; channel < 4; channel++) {
                        float normalized = Short.toUnsignedInt(this.emission[emissionBase + channel])
                                / 65_535.0F;
                        destination.set(
                                GiSemanticDirectFieldView.LE_SHORT,
                                offset + (long) channel * Short.BYTES,
                                Float.floatToFloat16(normalized)
                        );
                    }
                    destination.set(java.lang.foreign.ValueLayout.JAVA_BYTE, offset + 8L,
                            this.validity[cell]);
                    if (Byte.toUnsignedInt(this.validity[cell]) == GiSemanticValidity.KNOWN_CONTENT.abiId()) {
                        for (int face = 0; face < 6; face++) {
                            destination.set(java.lang.foreign.ValueLayout.JAVA_BYTE, offset + 9L + face,
                                    this.faces[cell * 6 + face]);
                        }
                    }
                    stamp = Math.max(stamp, this.contentGenerations[cell]);
                    ordinal++;
                }
            }
        }
        return stamp;
    }

    GiSemanticTransportFieldView.CopyResult copyTransportCascade(
            final int cascade,
            final MemorySegment destination
    ) {
        assertOwnerThread();
        if (cascade < 0 || cascade >= GiFieldLayout.CASCADE_COUNT) {
            throw new IllegalArgumentException("G6 transport cascade is outside the fixed field");
        }
        if (destination == null || destination.byteSize() != GiSemanticTransportFieldView.PAYLOAD_BYTES) {
            throw new IllegalArgumentException("GI transport destination must match one cascade exactly");
        }
        long contentStamp = 0L;
        int knownContentCells = 0;
        int unknownCells = 0;
        int cascadeOffset = cascade * GiFieldLayout.CELLS_PER_CASCADE;
        for (int cell = 0; cell < GiSemanticTransportFieldView.CELL_COUNT; cell++) {
            long offset = (long) cell * GiSemanticTransportFieldView.CELL_BYTES;
            int sourceCell = cascadeOffset + cell;
            int validityId = Byte.toUnsignedInt(this.validity[sourceCell]);
            boolean content = validityId == GiSemanticValidity.KNOWN_CONTENT.abiId();
            boolean empty = validityId == GiSemanticValidity.KNOWN_EMPTY.abiId();
            boolean unknown = validityId == GiSemanticValidity.UNKNOWN.abiId();
            boolean fallback = validityId == GiSemanticValidity.KNOWN_FALLBACK.abiId();
            int rgbBase = sourceCell * 3;
            if (content) {
                destination.set(LE_SHORT_UNALIGNED, offset, this.albedoRgb[rgbBase]);
                destination.set(LE_SHORT_UNALIGNED, offset + 2L, this.albedoRgb[rgbBase + 1]);
                destination.set(LE_SHORT_UNALIGNED, offset + 4L, this.albedoRgb[rgbBase + 2]);
                destination.set(LE_SHORT_UNALIGNED, offset + 6L,
                        (short) (Byte.toUnsignedInt(this.occupancy[sourceCell]) * 257));
                int faceBase = sourceCell * 6;
                for (int face = 0; face < 6; face++) {
                    destination.set(ValueLayout.JAVA_BYTE, offset + 8L + face,
                            this.faces[faceBase + face]);
                }
                knownContentCells++;
            } else {
                destination.set(LE_SHORT_UNALIGNED, offset, (short) 0);
                destination.set(LE_SHORT_UNALIGNED, offset + 2L, (short) 0);
                destination.set(LE_SHORT_UNALIGNED, offset + 4L, (short) 0);
                destination.set(LE_SHORT_UNALIGNED, offset + 6L,
                        empty ? (short) 0 : (short) 0xffff);
                for (int face = 0; face < 6; face++) {
                    destination.set(ValueLayout.JAVA_BYTE, offset + 8L + face, (byte) 0);
                }
            }
            destination.set(ValueLayout.JAVA_BYTE, offset + 14L, this.validity[sourceCell]);
            destination.set(ValueLayout.JAVA_BYTE, offset + 15L,
                    unknown || fallback ? (byte) 0 : this.coverage[sourceCell]);
            if (unknown || fallback) {
                unknownCells++;
            }
            contentStamp = Math.max(contentStamp, this.contentGenerations[sourceCell]);
        }
        if (knownContentCells > 0 && contentStamp <= 0L) {
            throw new IllegalStateException("G4 accepted content has no deterministic content stamp");
        }
        return new GiSemanticTransportFieldView.CopyResult(
                contentStamp, knownContentCells, unknownCells
        );
    }

    public GiSemanticFieldSnapshot snapshot() {
        assertOwnerThread();
        return new GiSemanticFieldSnapshot(
                this.world, this.clipmapGeneration, this.palette.generation(), this.contentGeneration,
                this.palette.digest(),
                this.origins, this.albedoRgb, this.emission, this.occupancy, this.medium,
                this.validity, this.provenance, this.faces, this.coverage, this.materialIds,
                this.contentGenerations, this.residentTags.size()
        );
    }

    private void deposit(final long sectionKey, final long contentGeneration,
                         final GiSemanticSectionSnapshot snapshot,
                         final boolean semanticGeometryMutation) {
        int sectionBlockX = GiSemanticCoordinates.sectionToBlock(GiSemanticCoordinates.sectionX(sectionKey));
        int sectionBlockY = GiSemanticCoordinates.sectionToBlock(GiSemanticCoordinates.sectionY(sectionKey));
        int sectionBlockZ = GiSemanticCoordinates.sectionToBlock(GiSemanticCoordinates.sectionZ(sectionKey));
        for (int cascade = 0; cascade < GiFieldLayout.CASCADE_COUNT; cascade++) {
            int cellSize = GiFieldLayout.cellSizeBlocks(cascade);
            int localEdge = GiSemanticSectionSnapshot.CASCADE_CELL_EDGES[cascade];
            int originIndex = cascade * 3;
            int fieldStartX = Math.floorDiv(sectionBlockX - this.origins[originIndex], cellSize);
            int fieldStartY = Math.floorDiv(sectionBlockY - this.origins[originIndex + 1], cellSize);
            int fieldStartZ = Math.floorDiv(sectionBlockZ - this.origins[originIndex + 2], cellSize);
            for (int z = 0; z < localEdge; z++) {
                int fieldZ = fieldStartZ + z;
                if (fieldZ < 0 || fieldZ >= GiFieldLayout.CELLS_PER_AXIS) continue;
                for (int y = 0; y < localEdge; y++) {
                    int fieldY = fieldStartY + y;
                    if (fieldY < 0 || fieldY >= GiFieldLayout.CELLS_PER_AXIS) continue;
                    for (int x = 0; x < localEdge; x++) {
                        int fieldX = fieldStartX + x;
                        if (fieldX < 0 || fieldX >= GiFieldLayout.CELLS_PER_AXIS) continue;
                        int source = GiSemanticSectionSnapshot.cascadeCellIndex(cascade, x, y, z);
                        int destination = cascade * GiFieldLayout.CELLS_PER_CASCADE
                                + GiFieldLayout.cellIndex(fieldX, fieldY, fieldZ, GiFieldLayout.CELLS_PER_AXIS);
                        boolean hadKnownGeometry = this.validity[destination]
                                != GiSemanticValidity.UNKNOWN.abiId();
                        boolean fineTopologyChanged = updateFineTopology(
                                snapshot, cascade, x, y, z, destination
                        );
                        copyCell(snapshot, source, destination, contentGeneration,
                                semanticGeometryMutation, hadKnownGeometry, fineTopologyChanged);
                    }
                }
            }
        }
    }

    private boolean updateFineTopology(final GiSemanticSectionSnapshot snapshot, final int cascade,
                                       final int cellX, final int cellY, final int cellZ,
                                       final int destination) {
        if (cascade == 0) {
            this.emissionEscapeMasks[destination] = 63;
            return false;
        }
        int edge = GiFieldLayout.cellSizeBlocks(cascade);
        int wordsPerCell = edge * edge * edge / 64;
        int base = (destination % GiCoarseTopology.CELL_COUNT) * wordsPerCell;
        long[] words = this.fineOccupancy[cascade];
        boolean fineChanged = false;
        for (int word = 0; word < wordsPerCell; word++) {
            long bits = 0;
            for (int bit = 0; bit < 64; bit++) {
                int local = word * 64 + bit;
                int x = local % edge, y = (local / edge) % edge, z = local / (edge * edge);
                int fine = GiSemanticSectionSnapshot.cascadeCellIndex(0,
                        cellX * edge + x, cellY * edge + y, cellZ * edge + z);
                if (Byte.toUnsignedInt(snapshot.validityUnchecked(fine))
                        != GiSemanticValidity.KNOWN_EMPTY.abiId()) bits |= 1L << bit;
            }
            fineChanged |= words[base + word] != bits;
            words[base + word] = bits;
        }
        int mask = 63;
        boolean emitter = false;
        for (int z = 0; z < edge; z++) for (int y = 0; y < edge; y++) for (int x = 0; x < edge; x++) {
            int fine = GiSemanticSectionSnapshot.cascadeCellIndex(0,
                    cellX * edge + x, cellY * edge + y, cellZ * edge + z);
            if (Short.toUnsignedInt(snapshot.emissionUnchecked(fine * 4 + 3)) == 0) continue;
            emitter = true;
            for (int face = 0; face < 6; face++) {
                if ((mask & (1 << face)) != 0 && !GiCoarseTopology.emitterCanExit(
                        words, base, edge, x, y, z, face)) mask &= ~(1 << face);
            }
        }
        byte escape = (byte) (emitter ? mask : 0);
        boolean escapeChanged = this.emissionEscapeMasks[destination] != escape;
        this.emissionEscapeMasks[destination] = escape;
        if (fineChanged) touchGeometryCell(destination);
        if (fineChanged || escapeChanged) touchDirectCell(destination);
        return fineChanged;
    }

    private void copyCell(final GiSemanticSectionSnapshot source, final int sourceCell,
                          final int destinationCell, final long contentGeneration,
                          final boolean semanticGeometryMutation,
                          final boolean hadKnownGeometry, final boolean fineTopologyChanged) {
        // Brick stamps fence both G3 emission and G6 material/geometry dependencies.
        // A new accepted owner/revision does not dirty identical physical cell truth.
        boolean physicalChanged = !samePhysicalCell(source, sourceCell, destinationCell);
        // Validity transitions retain G3's local brick revision behavior. The independent
        // semantic cascade generation below also fences G6 for established geometry edits.
        boolean geometryChanged = this.validity[destinationCell]
                != source.validityUnchecked(sourceCell);
        for (int channel = 0; channel < 3; channel++) {
            this.albedoRgb[destinationCell * 3 + channel] = source.albedoUnchecked(sourceCell * 3 + channel);
        }
        for (int channel = 0; channel < 4; channel++) {
            this.emission[destinationCell * 4 + channel] = source.emissionUnchecked(sourceCell * 4 + channel);
        }
        for (int face = 0; face < 6; face++) {
            this.faces[destinationCell * 6 + face] = source.faceWeightUnchecked(sourceCell * 6 + face);
        }
        this.occupancy[destinationCell] = source.occupancyUnchecked(sourceCell);
        this.medium[destinationCell] = source.mediumMaskUnchecked(sourceCell);
        this.validity[destinationCell] = source.validityUnchecked(sourceCell);
        this.provenance[destinationCell] = source.provenanceUnchecked(sourceCell);
        this.coverage[destinationCell] = source.knownCoverageUnchecked(sourceCell);
        this.materialIds[destinationCell] = source.dominantMaterialIdUnchecked(sourceCell);
        this.contentGenerations[destinationCell] = contentGeneration;
        if (physicalChanged) touchDirectCell(destinationCell);
        if (geometryChanged) {
            touchGeometryCell(destinationCell);
            if (semanticGeometryMutation && hadKnownGeometry) {
                touchGeometryMutationCascade(destinationCell / GiFieldLayout.CELLS_PER_CASCADE);
            }
        }
        // UNKNOWN is a conservative opaque barrier. Its first accepted section payload is a
        // coverage refinement and remains ordinary local G3/G6 replay dirt. Once a cell has
        // authoritative geometry, a validity or fine-topology change can alter the binary
        // occlusion proof and must fail closed across the receiving cascade. Same-validity
        // occupancy, medium, coverage, and face-weight deltas remain local content dirt: G3
        // rays traverse KNOWN_EMPTY vs non-empty topology, while G6 consumes those payloads.
        if (semanticGeometryMutation && hadKnownGeometry
                && fineTopologyChanged
                && !geometryChanged) {
            touchGeometryMutationCascade(destinationCell / GiFieldLayout.CELLS_PER_CASCADE);
        }
    }

    private boolean samePhysicalCell(final GiSemanticSectionSnapshot source,
                                     final int sourceCell, final int destinationCell) {
        for (int channel = 0; channel < 3; channel++) {
            if (this.albedoRgb[destinationCell * 3 + channel]
                    != source.albedoUnchecked(sourceCell * 3 + channel)) return false;
        }
        for (int channel = 0; channel < 4; channel++) {
            if (this.emission[destinationCell * 4 + channel]
                    != source.emissionUnchecked(sourceCell * 4 + channel)) return false;
        }
        for (int face = 0; face < 6; face++) {
            if (this.faces[destinationCell * 6 + face]
                    != source.faceWeightUnchecked(sourceCell * 6 + face)) return false;
        }
        return this.occupancy[destinationCell] == source.occupancyUnchecked(sourceCell)
                && this.medium[destinationCell] == source.mediumMaskUnchecked(sourceCell)
                && this.validity[destinationCell] == source.validityUnchecked(sourceCell)
                && this.provenance[destinationCell] == source.provenanceUnchecked(sourceCell)
                && this.coverage[destinationCell] == source.knownCoverageUnchecked(sourceCell)
                && this.materialIds[destinationCell] == source.dominantMaterialIdUnchecked(sourceCell);
    }

    private void scrollCascade(final int cascade, final int deltaX, final int deltaY, final int deltaZ) {
        int edge = GiFieldLayout.CELLS_PER_AXIS;
        int x = deltaX < 0 ? edge - 1 : 0;
        int y = deltaY < 0 ? edge - 1 : 0;
        int z = deltaZ < 0 ? edge - 1 : 0;
        int xEnd = deltaX < 0 ? -1 : edge;
        int yEnd = deltaY < 0 ? -1 : edge;
        int zEnd = deltaZ < 0 ? -1 : edge;
        int xStep = deltaX < 0 ? -1 : 1;
        int yStep = deltaY < 0 ? -1 : 1;
        int zStep = deltaZ < 0 ? -1 : 1;
        int cascadeOffset = cascade * GiFieldLayout.CELLS_PER_CASCADE;
        for (int destinationZ = z; destinationZ != zEnd; destinationZ += zStep) {
            int sourceZ = destinationZ + deltaZ;
            for (int destinationY = y; destinationY != yEnd; destinationY += yStep) {
                int sourceY = destinationY + deltaY;
                for (int destinationX = x; destinationX != xEnd; destinationX += xStep) {
                    int sourceX = destinationX + deltaX;
                    int destination = cascadeOffset
                            + GiFieldLayout.cellIndex(destinationX, destinationY, destinationZ, edge);
                    if (sourceX < 0 || sourceX >= edge || sourceY < 0 || sourceY >= edge
                            || sourceZ < 0 || sourceZ >= edge) {
                        clearFieldCell(destination);
                    } else {
                        int source = cascadeOffset + GiFieldLayout.cellIndex(sourceX, sourceY, sourceZ, edge);
                        copyFieldCell(source, destination);
                    }
                }
            }
        }
    }

    private void copyFieldCell(final int source, final int destination) {
        if (source == destination) return;
        int cascade = destination / GiCoarseTopology.CELL_COUNT;
        if (cascade != 0) {
            int count = cascade == 1 ? 1 : 8;
            System.arraycopy(this.fineOccupancy[cascade], (source % GiCoarseTopology.CELL_COUNT) * count,
                    this.fineOccupancy[cascade], (destination % GiCoarseTopology.CELL_COUNT) * count, count);
        }
        this.emissionEscapeMasks[destination] = this.emissionEscapeMasks[source];
        System.arraycopy(this.albedoRgb, source * 3, this.albedoRgb, destination * 3, 3);
        System.arraycopy(this.emission, source * 4, this.emission, destination * 4, 4);
        System.arraycopy(this.faces, source * 6, this.faces, destination * 6, 6);
        this.occupancy[destination] = this.occupancy[source];
        this.medium[destination] = this.medium[source];
        this.validity[destination] = this.validity[source];
        this.provenance[destination] = this.provenance[source];
        this.coverage[destination] = this.coverage[source];
        this.materialIds[destination] = this.materialIds[source];
        this.contentGenerations[destination] = this.contentGenerations[source];
        touchDirectCell(destination);
        touchGeometryCell(destination);
    }

    private void clearCascade(final int cascade) {
        int start = cascade * GiFieldLayout.CELLS_PER_CASCADE;
        int end = start + GiFieldLayout.CELLS_PER_CASCADE;
        for (int cell = start; cell < end; cell++) {
            clearFieldCell(cell);
        }
    }

    private void clearFieldCell(final int cell) {
        int cascade = cell / GiCoarseTopology.CELL_COUNT;
        if (cascade != 0) {
            int count = cascade == 1 ? 1 : 8;
            int start = (cell % GiCoarseTopology.CELL_COUNT) * count;
            Arrays.fill(this.fineOccupancy[cascade], start, start + count, -1L);
        }
        this.emissionEscapeMasks[cell] = 0;
        Arrays.fill(this.albedoRgb, cell * 3, cell * 3 + 3, (short) 0);
        Arrays.fill(this.emission, cell * 4, cell * 4 + 4, (short) 0);
        Arrays.fill(this.faces, cell * 6, cell * 6 + 6, (byte) 0);
        this.occupancy[cell] = (byte) 0xff;
        this.medium[cell] = (byte) GiSemanticMedium.UNKNOWN_CONSERVATIVE.mask();
        this.validity[cell] = (byte) GiSemanticValidity.UNKNOWN.abiId();
        this.provenance[cell] = 0;
        this.coverage[cell] = 0;
        this.materialIds[cell] = (short) GiSemanticPalette.UNKNOWN_ID;
        this.contentGenerations[cell] = 0L;
        touchDirectCell(cell);
        touchGeometryCell(cell);
    }

    private boolean intersectsAnyCascade(final long sectionKey) {
        long minX = (long) GiSemanticCoordinates.sectionX(sectionKey) * 16L;
        long minY = (long) GiSemanticCoordinates.sectionY(sectionKey) * 16L;
        long minZ = (long) GiSemanticCoordinates.sectionZ(sectionKey) * 16L;
        long maxX = minX + 16L;
        long maxY = minY + 16L;
        long maxZ = minZ + 16L;
        for (int cascade = 0; cascade < GiFieldLayout.CASCADE_COUNT; cascade++) {
            int index = cascade * 3;
            long span = GiFieldLayout.spanBlocks(cascade);
            if (maxX > this.origins[index] && minX < this.origins[index] + span
                    && maxY > this.origins[index + 1] && minY < this.origins[index + 1] + span
                    && maxZ > this.origins[index + 2] && minZ < this.origins[index + 2] + span) {
                return true;
            }
        }
        return false;
    }

    private void clearSection(final long sectionKey) {
        deposit(sectionKey, 0L, GiSemanticSectionSnapshot.unknown(), true);
    }

    private void clearTruth(final boolean advanceContentGeneration) {
        Arrays.fill(this.albedoRgb, (short) 0);
        Arrays.fill(this.emission, (short) 0);
        Arrays.fill(this.fineOccupancy[1], -1L);
        Arrays.fill(this.fineOccupancy[2], -1L);
        Arrays.fill(this.emissionEscapeMasks, (byte) 0);
        Arrays.fill(this.occupancy, (byte) 0xff);
        Arrays.fill(this.medium, (byte) GiSemanticMedium.UNKNOWN_CONSERVATIVE.mask());
        Arrays.fill(this.validity, (byte) GiSemanticValidity.UNKNOWN.abiId());
        Arrays.fill(this.provenance, (byte) 0);
        Arrays.fill(this.faces, (byte) 0);
        Arrays.fill(this.coverage, (byte) 0);
        Arrays.fill(this.materialIds, (short) GiSemanticPalette.UNKNOWN_ID);
        Arrays.fill(this.contentGenerations, 0L);
        touchAllDirectBricks();
        this.residentTags.clear();
        if (advanceContentGeneration) {
            for (int cascade = 0; cascade < GiFieldLayout.CASCADE_COUNT; cascade++) {
                touchGeometryMutationCascade(cascade);
            }
            this.contentGeneration = Math.incrementExact(this.contentGeneration);
        }
    }

    private void setOrigins(final int x, final int y, final int z) {
        int[] next = centeredOrigins(x, y, z);
        System.arraycopy(next, 0, this.origins, 0, next.length);
    }

    private void touchDirectCell(final int globalCell) {
        int cascade = globalCell / GiFieldLayout.CELLS_PER_CASCADE;
        int local = globalCell % GiFieldLayout.CELLS_PER_CASCADE;
        int x = local % GiFieldLayout.CELLS_PER_AXIS;
        int y = (local / GiFieldLayout.CELLS_PER_AXIS) % GiFieldLayout.CELLS_PER_AXIS;
        int z = local / (GiFieldLayout.CELLS_PER_AXIS * GiFieldLayout.CELLS_PER_AXIS);
        int brick = cascade * GiSemanticDirectFieldView.BRICKS_PER_CASCADE
                + (x / GiSemanticDirectFieldView.BRICK_EDGE)
                + (y / GiSemanticDirectFieldView.BRICK_EDGE)
                * GiSemanticDirectFieldView.BRICKS_PER_AXIS
                + (z / GiSemanticDirectFieldView.BRICK_EDGE)
                * GiSemanticDirectFieldView.BRICKS_PER_AXIS
                * GiSemanticDirectFieldView.BRICKS_PER_AXIS;
        this.directBrickRevisions[brick] = this.nextDirectRevision = Math.incrementExact(this.nextDirectRevision);
    }

    private void touchGeometryCell(final int globalCell) {
        int cascade = globalCell / GiFieldLayout.CELLS_PER_CASCADE;
        int local = globalCell % GiFieldLayout.CELLS_PER_CASCADE;
        int x = local % GiFieldLayout.CELLS_PER_AXIS;
        int y = (local / GiFieldLayout.CELLS_PER_AXIS) % GiFieldLayout.CELLS_PER_AXIS;
        int z = local / (GiFieldLayout.CELLS_PER_AXIS * GiFieldLayout.CELLS_PER_AXIS);
        int brick = cascade * GiSemanticDirectFieldView.BRICKS_PER_CASCADE
                + (x / GiSemanticDirectFieldView.BRICK_EDGE)
                + (y / GiSemanticDirectFieldView.BRICK_EDGE)
                * GiSemanticDirectFieldView.BRICKS_PER_AXIS
                + (z / GiSemanticDirectFieldView.BRICK_EDGE)
                * GiSemanticDirectFieldView.BRICKS_PER_AXIS
                * GiSemanticDirectFieldView.BRICKS_PER_AXIS;
        this.geometryBrickRevisions[brick] =
                this.nextGeometryRevision = Math.incrementExact(this.nextGeometryRevision);
    }

    private void touchGeometryMutationCascade(final int cascade) {
        this.geometryMutationGenerations[cascade] =
                Math.incrementExact(this.geometryMutationGenerations[cascade]);
    }

    private void touchAllDirectBricks() {
        for (int brick = 0; brick < this.directBrickRevisions.length; brick++) {
            this.directBrickRevisions[brick] = this.nextDirectRevision = Math.incrementExact(this.nextDirectRevision);
            this.geometryBrickRevisions[brick] =
                    this.nextGeometryRevision = Math.incrementExact(this.nextGeometryRevision);
        }
    }

    private static int[] centeredOrigins(final int x, final int y, final int z) {
        int[] output = new int[GiFieldLayout.CASCADE_COUNT * 3];
        for (int cascade = 0; cascade < GiFieldLayout.CASCADE_COUNT; cascade++) {
            output[cascade * 3] = GiFieldLayout.centeredOriginBlock(x, cascade);
            output[cascade * 3 + 1] = GiFieldLayout.centeredOriginBlock(y, cascade);
            output[cascade * 3 + 2] = GiFieldLayout.centeredOriginBlock(z, cascade);
        }
        return output;
    }

    private static GiSemanticWorldToken requireMatchingPalette(
            final GiSemanticWorldToken world,
            final GiSemanticPalette palette
    ) {
        if (world == null || palette == null || world.resourceEpoch() != palette.resourceEpoch()
                || world.materialEpoch() != palette.materialEpoch()) {
            throw new IllegalArgumentException("G2 palette epochs do not match the world token");
        }
        return world;
    }

    private void assertOwnerThread() {
        if (Thread.currentThread() != this.ownerThread) {
            throw new IllegalStateException("G2 field assembler is confined to its render thread");
        }
    }

    private static final class ResidentTag {
        private final long ownerToken;
        private final String snapshotDigest;
        private boolean placementCurrent = true;
        private boolean nearPlacementCurrent = true;

        private ResidentTag(final long ownerToken, final String snapshotDigest) {
            this.ownerToken = ownerToken;
            this.snapshotDigest = snapshotDigest;
        }

        private String snapshotDigest() { return this.snapshotDigest; }
    }
}
