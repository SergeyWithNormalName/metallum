package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionBvh;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRangeConfig;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionRuntime;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionTerrainPage;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionTerrainPagePublisher.Frame;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionTerrainPagePublisher.UnknownBounds;
import com.metallum.client.lighting.reflection.geometry.GeometryReflectionTraceDiagnostic;
import com.metallum.client.metal.render.bridge.MetalNativeBridge;
import com.metallum.client.metal.render.mtl.MTLRenderCommandEncoder;
import net.minecraft.core.SectionPos;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.TreeMap;

/** Fenced directory slots reference immutable, independently uploaded section pages. */
final class GeometryReflectionPagedTerrainGpu implements AutoCloseable {
    static final int ARENA_SLOT = 10;
    private static final int VECTOR_BYTES = 4 * Float.BYTES;
    private static final int WIDTH = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
    private static final int HEIGHT = GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS;
    private static final int GRID_WIDTH = WIDTH + 2;
    private static final int GRID_HEIGHT = HEIGHT + 2;
    private static final int FRINGE_CELLS = GRID_WIDTH * GRID_HEIGHT * GRID_WIDTH;
    private static final int MAX_LEAVES = 3 * FRINGE_CELLS;
    private static final int NODE_FLOATS = 12;
    private static final long HEADER_BYTES = GeometryReflectionBvh.HEADER_VECTORS * (long) VECTOR_BYTES;
    private static final long TREE_BYTES = HEADER_BYTES + (2L * MAX_LEAVES - 1) * NODE_FLOATS * Float.BYTES;
    private static final long ARENA_BYTES = GeometryReflectionBvh.MAX_FLOATS * (long) Float.BYTES;
    private static final long INACTIVE_PAGE_RETENTION_NANOS = 1_000_000_000L;
    private static final boolean PUBLICATION_RECEIPTS = "1".equals(System.getenv("METALLUM_GEOMETRY_DIAGNOSTIC"));

    private static final int TERRAIN = 1;
    private static final int CHEST = 2;
    private static final int UNKNOWN = 3;
    private static final int MISSING_PAGE = -1;

    private final MetalDevice device;
    private final GeometryReflectionGuardSlotPool directorySlots =
            new GeometryReflectionGuardSlotPool(MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT + 1);
    private final Buffer[] directories = new Buffer[directorySlots.slotCount()];
    private final SectionGrid grid;
    private final boolean traversalStreams;
    private Buffer arena;
    private final IdentityHashMap<GeometryReflectionTerrainPage, Allocation> pages = new IdentityHashMap<>();
    private final TreeMap<Long, Long> freeRanges = new TreeMap<>();
    private int directory = -1;
    private Frame published;
    private List<Allocation> activePages = List.of();
    private int unknownLeaves;
    private boolean allocationMiss;
    private long lastUploadCompleted = Long.MIN_VALUE;
    private long lastUploadSourceFrame = Long.MIN_VALUE;
    private long pinnedSubmit = Long.MIN_VALUE;
    private long directoryRevision;
    private long residentBytes;
    private long peakResidentBytes;
    private long totalPageUploadBytes;
    private long nextTrimNanos;
    private long nextReceiptNanos;

    GeometryReflectionPagedTerrainGpu(MetalDevice device) {
        this(device, false);
    }

    GeometryReflectionPagedTerrainGpu(MetalDevice device, boolean traversalStreams) {
        this.device = device;
        this.traversalStreams = traversalStreams;
        grid = !traversalStreams && GeometryReflectionRuntime.cellLookupEnabled() ? new SectionGrid() : null;
        try {
            arena = allocate(ARENA_BYTES);
            freeRanges.put(0L, ARENA_BYTES);
            for (int slot = 0; slot < directories.length; slot++) directories[slot] = allocate(directoryBytes());
        } catch (RuntimeException failure) {
            close();
            throw failure;
        }
    }

    long capacityBytes() {
        return ARENA_BYTES + directories.length * directoryBytes();
    }

    private long directoryBytes() { return TREE_BYTES + (grid == null ? 0L : SectionGrid.MAX_BYTES); }

    int slot() { return directory; }
    int unknownLeaves() { return unknownLeaves; }
    long revision() { return directoryRevision; }
    long sourceRevision() { return published == null ? -1L : published.revision(); }
    boolean needsPublication(Frame frame) { return published != frame; }
    boolean matches(Frame frame, Object currentWorld) {
        return frame != null && published == frame && frame.worldIdentity() == currentWorld;
    }

    /** Never reuse a stale directory when the input field or source authority has changed. */
    boolean prepare(Frame frame, long sourceFrameId, long completedSubmit) {
        directorySlots.advanceCompleted(completedSubmit);
        long start = System.nanoTime();
        trimInactive(start, completedSubmit);
        if (frame == null) {
            clearDirectory();
            return false;
        }
        if (published == frame && (!allocationMiss || lastUploadCompleted == completedSubmit
                || lastUploadSourceFrame == sourceFrameId)) return true;

        int slot = directorySlots.findWritableSlot(directory);
        if (slot < 0) return published == frame;
        lastUploadCompleted = completedSubmit;
        lastUploadSourceFrame = sourceFrameId;

        long uploadBytes = 0;
        allocationMiss = false;
        Allocation[] evictionOrder = evictionOrder(frame, completedSubmit);
        MemorySegment output = directories[slot].contents();
        output.asSlice(0, HEADER_BYTES).fill((byte) 0);
        List<Allocation> used = new ArrayList<>();
        List<Leaf> leaves = new ArrayList<>();
        boolean[] reported = new boolean[FRINGE_CELLS];
        if (grid != null) Arrays.fill(grid.coverage, false);
        int known = 0;
        int pending = 0;
        for (var cell : frame.cells()) {
            int x = SectionPos.x(cell.key()) - frame.originX();
            int y = SectionPos.y(cell.key()) - frame.originY();
            int z = SectionPos.z(cell.key()) - frame.originZ();
            if (x < -1 || x > WIDTH || y < -1 || y > HEIGHT || z < -1 || z > WIDTH) continue;
            reported[fringeIndex(x, y, z)] = true;
            int bx = x * 16, by = y * 16, bz = z * 16;
            boolean complete = cell.terrainKnown() && cell.chestKnown();
            Leaf unknown = null;
            if (!complete) {
                unknown = unknownLeaf(cell.unknownBounds(), frame, bx, by, bz);
            }
            for (int kind = TERRAIN; kind <= CHEST; kind++) {
                GeometryReflectionTerrainPage page = kind == TERRAIN ? cell.terrain() : cell.chest();
                if (page == null || page.isEmpty()) continue;
                Allocation allocation = pages.get(page);
                if (allocation == null) {
                    allocation = upload(page, evictionOrder);
                    if (allocation != null) uploadBytes += page.byteLength();
                }
                Leaf leaf = Leaf.forPage(page, allocation, bx, by, bz, kind);
                if (allocation == null) {
                    allocationMiss = true;
                    unknown = Leaf.unionUnknown(unknown, leaf.asUnknown());
                } else {
                    allocation.lastDirectory = directoryRevision + 1;
                    allocation.lastReferencedNanos = start;
                    leaves.add(leaf);
                    used.add(allocation);
                }
            }
            if (unknown != null) {
                leaves.add(unknown);
                pending++;
            }
            // The DDA handles unknown cells with no tight witness. A tight witness can
            // instead clip the individual ray in the directory traversal.
            if (complete || !cell.unknownBounds().isEmpty()) {
                if (grid != null) grid.coverage[fringeIndex(x, y, z)] = true;
                if (x >= 0 && x < WIDTH && y >= 0 && y < HEIGHT && z >= 0 && z < WIDTH) {
                    int index = GeometryReflectionRangeConfig.cellIndex(x, y, z);
                    output.setAtIndex(ValueLayout.JAVA_FLOAT, 8L + index, 1f);
                    known++;
                }
            }
        }
        for (int z = -1; z <= WIDTH; z++) {
            for (int y = -1; y <= HEIGHT; y++) {
                for (int x = -1; x <= WIDTH; x++) {
                    if (reported[fringeIndex(x, y, z)]) continue;
                    leaves.add(Leaf.unknownSection(x * 16, y * 16, z * 16));
                    pending++;
                }
            }
        }
        if (leaves.size() > MAX_LEAVES) throw new IllegalStateException("Reflection directory overflow");
        Leaf[] sorted = leaves.toArray(Leaf[]::new);
        int[] leafNodes = grid == null ? null : grid.leafNodes;
        int nodes;
        int exactEnd = 0;
        if (traversalStreams) {
            // Unresolved bounds certify or reject a winner. They must not enlarge
            // the geometric tree for every sky ray that has no possible winner.
            int split = 0;
            for (int index = 0; index < sorted.length; index++) {
                if (sorted[index].kind == UNKNOWN) continue;
                Leaf displaced = sorted[split];
                sorted[split++] = sorted[index];
                sorted[index] = displaced;
            }
            if (split > 0) exactEnd = writeTree(output, sorted, null, 0, split, 0);
            nodes = split == sorted.length ? exactEnd
                    : writeTree(output, sorted, null, split, sorted.length, exactEnd);
        } else {
            nodes = sorted.length == 0 ? 0 : writeTree(output, sorted, leafNodes, 0, sorted.length, 0);
        }
        int treeVectors = GeometryReflectionBvh.HEADER_VECTORS + nodes * (NODE_FLOATS / 4);
        int gridVectors = grid == null ? 0 : grid.write(output, treeVectors, sorted);
        if (grid != null && gridVectors == 0) {
            Metallum.LOGGER.warn("GEOMETRY_REFLECTION_CELL_GRID_FALLBACK source_revision={} leaves={}",
                    frame.revision(), sorted.length);
        }
        output.setAtIndex(ValueLayout.JAVA_FLOAT, 0, frame.originX() * 16f);
        output.setAtIndex(ValueLayout.JAVA_FLOAT, 1, frame.originY() * 16f);
        output.setAtIndex(ValueLayout.JAVA_FLOAT, 2, frame.originZ() * 16f);
        output.setAtIndex(ValueLayout.JAVA_FLOAT, 3, 1f);
        writeDirectoryMetadata(output, nodes, exactEnd, traversalStreams, directoryRevision + 1);

        if (directory >= 0) directorySlots.retire(directory);
        directorySlots.publish(slot);
        directory = slot;
        published = frame;
        activePages = List.copyOf(used);
        pinnedSubmit = Long.MIN_VALUE;
        unknownLeaves = pending;
        directoryRevision++;
        totalPageUploadBytes += uploadBytes;
        long now = System.nanoTime();
        if (PUBLICATION_RECEIPTS && (nextReceiptNanos == 0L || now - nextReceiptNanos >= 0L)) {
            nextReceiptNanos = now + 250_000_000L;
            Metallum.LOGGER.info("GEOMETRY_REFLECTION_PAGED_PUBLISH revision={} source_revision={} origin={},{},{} coverage_known={} unknown_leaves={} active_pages={} resident_pages={} resident_bytes={} peak_resident_bytes={} page_upload_bytes={} total_page_upload_bytes={} directory_bytes={} cell_grid={} allocation_miss={} cpu_ms={}",
                    directoryRevision, frame.revision(), frame.originX(), frame.originY(), frame.originZ(),
                    known, pending, activePages.size(), pages.size(), residentBytes, peakResidentBytes, uploadBytes,
                    totalPageUploadBytes, (long) (treeVectors + gridVectors) * VECTOR_BYTES, gridVectors != 0,
                    allocationMiss, (now - start) / 1e6);
        }
        if (GeometryReflectionTraceDiagnostic.ENABLED && "MEASURE".equals(GeometryReflectionTraceDiagnostic.phase)
                && pending > 0) {
            recordUnknownBounds(frame, sorted);
        }
        return true;
    }

    static void writeDirectoryMetadata(MemorySegment output, int nodes, int exactEnd, boolean traversalStreams,
                                       long revision) {
        output.setAtIndex(ValueLayout.JAVA_FLOAT, 4, nodes);
        output.setAtIndex(ValueLayout.JAVA_FLOAT, 5, exactEnd);
        // directory[1].z holds the horizontal half-width in blocks for Hybrid.
        // The separate cell grid layout uses this word for its reference base.
        if (traversalStreams) output.setAtIndex(ValueLayout.JAVA_FLOAT, 6,
                WIDTH * GeometryReflectionRangeConfig.SECTION_BLOCKS * 0.5f);
        output.setAtIndex(ValueLayout.JAVA_FLOAT, 7, revision & 0xffffffL);
    }

    private void recordUnknownBounds(Frame frame, Leaf[] leaves) {
        int ox = frame.originX() * 16, oy = frame.originY() * 16, oz = frame.originZ() * 16;
        StringBuilder boxes = new StringBuilder();
        for (Leaf leaf : leaves) {
            if (leaf.kind != UNKNOWN) continue;
            if (!boxes.isEmpty()) boxes.append('|');
            boxes.append((ox + leaf.x) >> 4).append(',').append((oy + leaf.y) >> 4)
                    .append(',').append((oz + leaf.z) >> 4).append(':')
                    .append(ox + (double) leaf.minX).append(',').append(oy + (double) leaf.minY).append(',')
                    .append(oz + (double) leaf.minZ).append(':')
                    .append(ox + (double) leaf.maxX).append(',').append(oy + (double) leaf.maxY).append(',')
                    .append(oz + (double) leaf.maxZ);
        }
        Metallum.LOGGER.info("GEOMETRY_REFLECTION_PAGED_UNKNOWN revision={} source_revision={} boxes={}",
                directoryRevision, frame.revision(), boxes);
    }

    private static int fringeIndex(int x, int y, int z) {
        return x + 1 + GRID_WIDTH * (y + 1 + GRID_HEIGHT * (z + 1));
    }

    MemorySegment pinDirectory(long submit) {
        if (directory < 0) return MemorySegment.NULL;
        if (pinnedSubmit != submit) {
            pinnedSubmit = submit;
            directorySlots.noteUse(directory, submit);
            for (Allocation page : activePages) page.lastSubmit = Math.max(page.lastSubmit, submit);
        }
        return directories[directory].handle();
    }

    MemorySegment arenaHandle() {
        return arena.handle();
    }

    void bind(MTLRenderCommandEncoder encoder, long submit, boolean valid, MemorySegment disabled) {
        int fragment = MetalCompiledRenderPipeline.STAGE_FRAGMENT;
        encoder.setBuffer(valid ? pinDirectory(submit) : disabled, 0,
                GeometryReflectionGpuResources.BUFFER_SLOT, fragment);
        encoder.setBuffer(valid ? arena.handle() : disabled, 0, ARENA_SLOT, fragment);
    }

    private void clearDirectory() {
        if (directory >= 0) directorySlots.retire(directory);
        directory = -1;
        published = null;
        activePages = List.of();
        pinnedSubmit = Long.MIN_VALUE;
        unknownLeaves = 0;
    }

    private Allocation[] evictionOrder(Frame frame, long completedSubmit) {
        IdentityHashMap<GeometryReflectionTerrainPage, Boolean> requested = new IdentityHashMap<>();
        for (var cell : frame.cells()) {
            if (cell.terrain() != null) requested.put(cell.terrain(), true);
            if (cell.chest() != null) requested.put(cell.chest(), true);
        }
        return pages.values().stream()
                .filter(page -> page.lastSubmit <= completedSubmit && !requested.containsKey(page.page))
                .sorted(Comparator.comparingLong(page -> page.lastDirectory))
                .toArray(Allocation[]::new);
    }

    private void trimInactive(long now, long completedSubmit) {
        if (nextTrimNanos != 0L && now - nextTrimNanos < 0L) return;
        nextTrimNanos = now + INACTIVE_PAGE_RETENTION_NANOS / 2;
        var iterator = pages.values().iterator();
        while (iterator.hasNext()) {
            Allocation candidate = iterator.next();
            if ((directory >= 0 && candidate.lastDirectory == directoryRevision)
                    || candidate.lastSubmit > completedSubmit
                    || now - candidate.lastReferencedNanos < INACTIVE_PAGE_RETENTION_NANOS) continue;
            iterator.remove();
            freeRange(candidate);
        }
    }

    private Allocation upload(GeometryReflectionTerrainPage page, Allocation[] evictionOrder) {
        long bytes = page.byteLength();
        if (bytes <= 0 || bytes % VECTOR_BYTES != 0 || bytes > ARENA_BYTES) return null;
        bytes = slotBytes(bytes);
        // A section can be rebuilt repeatedly while the camera stands still.
        // Recycle its superseded versions before splitting unrelated free space.
        // evictionOrder excludes everything requested or still in flight.
        for (int i = 0; i < evictionOrder.length; i++) {
            Allocation old = evictionOrder[i];
            if (old == null || old.page.sectionKey() != page.sectionKey()) continue;
            evictionOrder[i] = null;
            pages.remove(old.page);
            freeRange(old);
        }
        Long address = reserve(freeRanges, bytes);
        for (int i = 0; address == null && i < evictionOrder.length; i++) {
            Allocation victim = evictionOrder[i];
            if (victim == null) continue;
            evictionOrder[i] = null;
            pages.remove(victim.page);
            freeRange(victim);
            address = reserve(freeRanges, bytes);
        }
        // Size-class padding is optional. An exact gap is cheaper than
        // scattering and can still fit when alignment of separate streams cannot.
        if (address == null && bytes != page.byteLength()) {
            bytes = page.byteLength();
            address = reserve(freeRanges, bytes);
        }
        long[] parts = null;
        if (address == null) {
            // The free bytes may be spread across many retired sections. Keep
            // traversal local, and place material records in the remaining gaps.
            if (!traversalStreams || ARENA_BYTES - residentBytes < page.byteLength()) return null;
            parts = reserveParts(freeRanges, page);
            if (parts == null) return null;
            address = parts[0];
            bytes = 0;
            for (int i = 0; i < parts.length; i++) bytes += partBytes(page, i);
        }
        Allocation allocation = new Allocation(page, address, parts, bytes);
        try {
            if (traversalStreams) page.copyTraversalStreamsTo(arena.contents(), address, parts);
            else page.copyTo(arena.contents(), address);
        } catch (RuntimeException failure) {
            releaseStorage(allocation);
            throw failure;
        }
        pages.put(page, allocation);
        residentBytes += bytes;
        peakResidentBytes = Math.max(peakResidentBytes, residentBytes);
        return allocation;
    }

    private void freeRange(Allocation allocation) {
        releaseStorage(allocation);
        residentBytes -= allocation.bytes;
    }

    private void releaseStorage(Allocation allocation) {
        if (allocation.parts == null) release(freeRanges, allocation.offset, allocation.bytes);
        else releaseParts(freeRanges, allocation.page, allocation.parts);
    }

    private static long partBytes(GeometryReflectionTerrainPage page, int part) {
        return (page.traversalPartBytes(part) + VECTOR_BYTES - 1) & -VECTOR_BYTES;
    }

    static long[] reserveParts(TreeMap<Long, Long> ranges, GeometryReflectionTerrainPage page) {
        long[] parts = new long[page.traversalPartCount()];
        Arrays.fill(parts, -1L);
        // Full material chunks are equal in size, followed by a possible
        // partial chunk. Insert the header and positions in descending size order.
        int head = 0;
        while (head + 1 < parts.length && partBytes(page, head + 1) > partBytes(page, 0)) head++;
        for (int i = 0; i < parts.length; i++) {
            int part = i < head ? i + 1 : i == head ? 0 : i;
            Long offset = reserve(ranges, partBytes(page, part));
            if (offset == null) {
                releaseParts(ranges, page, parts);
                return null;
            }
            parts[part] = offset;
        }
        return parts;
    }

    static void releaseParts(TreeMap<Long, Long> ranges, GeometryReflectionTerrainPage page, long[] parts) {
        for (int i = 0; i < parts.length; i++) {
            if (parts[i] >= 0) release(ranges, parts[i], partBytes(page, i));
        }
    }

    // Relighting or a leaf update can change a page by just a few triangles.
    // Use 32 size classes per octave so successive versions can reuse the same
    // holes after their last submit retires. Padding is below 1/32 of payload.
    static long slotBytes(long bytes) {
        long step = Math.max(VECTOR_BYTES, Long.highestOneBit(bytes) >>> 5);
        return Math.min(ARENA_BYTES, (bytes + step - 1) & -step);
    }

    static Long reserve(TreeMap<Long, Long> freeRanges, long length) {
        // Small updates must not split a large contiguous slot when a tighter one fits.
        long best = Long.MAX_VALUE;
        Long address = null;
        for (var range : freeRanges.entrySet()) {
            long available = range.getValue();
            if (available < length || available >= best) continue;
            address = range.getKey();
            best = available;
            if (best == length) break;
        }
        if (address == null) return null;
        freeRanges.remove(address);
        if (best > length) freeRanges.put(address + length, best - length);
        return address;
    }

    private static void release(TreeMap<Long, Long> freeRanges, long address, long length) {
        var previous = freeRanges.lowerEntry(address);
        if (previous != null && previous.getKey() + previous.getValue() == address) {
            freeRanges.remove(previous.getKey());
            address = previous.getKey();
            length += previous.getValue();
        }
        Long following = freeRanges.remove(address + length);
        freeRanges.put(address, length + (following == null ? 0L : following));
    }

    private Buffer allocate(long bytes) {
        MemorySegment handle = MetalNativeBridge.metallum_create_buffer(device.metalDeviceHandle(), bytes, 0L);
        if (MetalNativeBridge.isNullHandle(handle)) throw new IllegalStateException("Reflection page buffer allocation failed");
        MemorySegment mapped = MetalNativeBridge.metallum_get_buffer_contents(handle);
        if (MetalNativeBridge.isNullHandle(mapped)) {
            device.queueResourceRelease(handle);
            throw new IllegalStateException("Reflection page buffer is not mapped");
        }
        return new Buffer(handle, mapped.reinterpret(bytes));
    }

    @Override
    public void close() {
        if (arena != null) device.queueResourceRelease(arena.handle());
        arena = null;
        for (int slot = 0; slot < directories.length; slot++) {
            if (directories[slot] != null) device.queueResourceRelease(directories[slot].handle());
            directories[slot] = null;
        }
        clearDirectory();
        pages.clear();
        freeRanges.clear();
    }

    private static Leaf unknownLeaf(List<UnknownBounds> unresolved, Frame frame, int bx, int by, int bz) {
        if (unresolved.isEmpty()) return Leaf.unknownSection(bx, by, bz);
        double ox = frame.originX() * 16.0, oy = frame.originY() * 16.0, oz = frame.originZ() * 16.0;
        Leaf result = null;
        for (UnknownBounds b : unresolved) {
            Leaf leaf = new Leaf(lowerFloat(b.minX() - ox), lowerFloat(b.minY() - oy), lowerFloat(b.minZ() - oz),
                    upperFloat(b.maxX() - ox), upperFloat(b.maxY() - oy), upperFloat(b.maxZ() - oz),
                    bx, by, bz, MISSING_PAGE, UNKNOWN);
            result = Leaf.unionUnknown(result, leaf);
        }
        return result;
    }

    private static float lowerFloat(double value) {
        float result = (float) value;
        return result > value ? Math.nextDown(result) : result;
    }

    private static float upperFloat(double value) {
        float result = (float) value;
        return result < value ? Math.nextUp(result) : result;
    }

    /** Stackless tree: the right subtree begins at the left subtree's escape index. */
    private static int writeTree(MemorySegment output, Leaf[] leaves, int[] leafNodes, int from, int to, int node) {
        Leaf first = leaves[from];
        int length = to - from;
        if (length == 1) {
            if (leafNodes != null) leafNodes[from] = node;
            writeNode(output, node, node + 1, first);
            return node + 1;
        }
        float minX = first.minX, minY = first.minY, minZ = first.minZ;
        float maxX = first.maxX, maxY = first.maxY, maxZ = first.maxZ;
        for (int i = from + 1; i < to; i++) {
            Leaf leaf = leaves[i];
            minX = Math.min(minX, leaf.minX);
            minY = Math.min(minY, leaf.minY);
            minZ = Math.min(minZ, leaf.minZ);
            maxX = Math.max(maxX, leaf.maxX);
            maxY = Math.max(maxY, leaf.maxY);
            maxZ = Math.max(maxZ, leaf.maxZ);
        }
        float dx = maxX - minX, dy = maxY - minY, dz = maxZ - minZ;
        Comparator<Leaf> order = dx >= dy && dx >= dz ? Leaf.BY_X : dy >= dz ? Leaf.BY_Y : Leaf.BY_Z;
        Arrays.sort(leaves, from, to, order);
        int midpoint = from + length / 2;
        int right = writeTree(output, leaves, leafNodes, from, midpoint, node + 1);
        int escape = writeTree(output, leaves, leafNodes, midpoint, to, right);
        writeNode(output, node, escape, new Leaf(minX, minY, minZ, maxX, maxY, maxZ, 0, 0, 0, MISSING_PAGE, 0));
        return escape;
    }

    private static void writeNode(MemorySegment output, int node, int escape, Leaf leaf) {
        long i = GeometryReflectionBvh.HEADER_VECTORS * 4L + node * (long) NODE_FLOATS;
        output.setAtIndex(ValueLayout.JAVA_FLOAT, i, leaf.minX);
        output.setAtIndex(ValueLayout.JAVA_FLOAT, i + 1, leaf.minY);
        output.setAtIndex(ValueLayout.JAVA_FLOAT, i + 2, leaf.minZ);
        output.setAtIndex(ValueLayout.JAVA_FLOAT, i + 3, escape);
        output.setAtIndex(ValueLayout.JAVA_FLOAT, i + 4, leaf.maxX);
        output.setAtIndex(ValueLayout.JAVA_FLOAT, i + 5, leaf.maxY);
        output.setAtIndex(ValueLayout.JAVA_FLOAT, i + 6, leaf.maxZ);
        output.setAtIndex(ValueLayout.JAVA_FLOAT, i + 7, leaf.pageBase);
        output.setAtIndex(ValueLayout.JAVA_FLOAT, i + 8, leaf.x);
        output.setAtIndex(ValueLayout.JAVA_FLOAT, i + 9, leaf.y);
        output.setAtIndex(ValueLayout.JAVA_FLOAT, i + 10, leaf.z);
        output.setAtIndex(ValueLayout.JAVA_FLOAT, i + 11, leaf.kind);
    }

    private static final class SectionGrid {
        private static final int CELL_BITS = 11;
        private static final int CELL_MASK = (1 << CELL_BITS) - 1;
        private static final int MAX_REFERENCES = MAX_LEAVES * 27;
        private static final long MAX_BYTES = (FRINGE_CELLS + (MAX_REFERENCES + 1L) / 2) * VECTOR_BYTES;

        private final int[] leafNodes = new int[MAX_LEAVES];
        private final int[] leafSpans = new int[MAX_LEAVES];
        private final int[] sizes = new int[FRINGE_CELLS];
        private final int[] positions = new int[FRINGE_CELLS];
        private final boolean[] coverage = new boolean[FRINGE_CELLS];

        int write(MemorySegment output, int gridBase, Leaf[] leaves) {
            Arrays.fill(sizes, 0);
            int references = 0;
            for (int i = 0; i < leaves.length; i++) {
                Leaf leaf = leaves[i];
                int x0 = firstCell(leaf.minX, leaf.maxX);
                int y0 = firstCell(leaf.minY, leaf.maxY);
                int z0 = firstCell(leaf.minZ, leaf.maxZ);
                int x1 = lastCell(leaf.minX, leaf.maxX, WIDTH);
                int y1 = lastCell(leaf.minY, leaf.maxY, HEIGHT);
                int z1 = lastCell(leaf.minZ, leaf.maxZ, WIDTH);
                if (x0 > x1 || y0 > y1 || z0 > z1) {
                    leafSpans[i] = -1;
                    continue;
                }
                references += (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1);
                if (references > MAX_REFERENCES) return 0;
                leafSpans[i] = fringeIndex(x0, y0, z0) | fringeIndex(x1, y1, z1) << CELL_BITS;
                for (int z = z0; z <= z1; z++)
                    for (int y = y0; y <= y1; y++)
                        for (int x = x0; x <= x1; x++) sizes[fringeIndex(x, y, z)]++;
            }
            int refBase = gridBase + FRINGE_CELLS;
            int first = 0;
            for (int cell = 0; cell < FRINGE_CELLS; cell++) {
                positions[cell] = first;
                long offset = (gridBase + cell) * 4L;
                output.setAtIndex(ValueLayout.JAVA_FLOAT, offset, first);
                output.setAtIndex(ValueLayout.JAVA_FLOAT, offset + 1, sizes[cell]);
                output.setAtIndex(ValueLayout.JAVA_FLOAT, offset + 2, coverage[cell] ? 1f : 0f);
                first += sizes[cell];
            }
            for (int i = 0; i < leaves.length; i++) {
                int span = leafSpans[i];
                if (span < 0) continue;
                int low = span & CELL_MASK, high = span >>> CELL_BITS;
                int x0 = low % GRID_WIDTH, x1 = high % GRID_WIDTH;
                int y0 = low / GRID_WIDTH % GRID_HEIGHT, y1 = high / GRID_WIDTH % GRID_HEIGHT;
                int z0 = low / (GRID_WIDTH * GRID_HEIGHT), z1 = high / (GRID_WIDTH * GRID_HEIGHT);
                for (int z = z0; z <= z1; z++) {
                    for (int y = y0; y <= y1; y++) {
                        int row = GRID_WIDTH * (y + GRID_HEIGHT * z);
                        for (int x = x0; x <= x1; x++) {
                            long offset = refBase * 4L + positions[row + x]++ * 2L;
                            output.setAtIndex(ValueLayout.JAVA_FLOAT, offset, leafNodes[i]);
                            output.setAtIndex(ValueLayout.JAVA_FLOAT, offset + 1, span);
                        }
                    }
                }
            }
            output.setAtIndex(ValueLayout.JAVA_FLOAT, 5, gridBase);
            output.setAtIndex(ValueLayout.JAVA_FLOAT, 6, refBase);
            return FRINGE_CELLS + (references + 1) / 2;
        }

        private static int firstCell(float min, float max) {
            return Math.max(-1, (int) Math.floor(Math.nextDown(min - margin(min, max)) / 16.0));
        }

        private static int lastCell(float min, float max, int limit) {
            return Math.min(limit, (int) Math.floor(Math.nextUp(max + margin(min, max)) / 16.0));
        }

        private static float margin(float min, float max) {
            return Math.max(Math.abs(min), Math.abs(max)) * 2.5e-7f + 1.0e-6f;
        }
    }

    private record Buffer(MemorySegment handle, MemorySegment contents) {}

    private static final class Allocation {
        private final GeometryReflectionTerrainPage page;
        private final long offset;
        private final long[] parts;
        private final long bytes;
        private long lastSubmit = -1L;
        private long lastDirectory;
        private long lastReferencedNanos;
        private Allocation(GeometryReflectionTerrainPage page, long offset, long[] parts, long bytes) {
            this.page = page;
            this.offset = offset;
            this.parts = parts;
            this.bytes = bytes;
        }
    }

    private record Leaf(float minX, float minY, float minZ, float maxX, float maxY, float maxZ,
            int x, int y, int z, int pageBase, int kind) {
        private static final Comparator<Leaf> BY_X = Comparator.comparingDouble(leaf -> leaf.minX + leaf.maxX);
        private static final Comparator<Leaf> BY_Y = Comparator.comparingDouble(leaf -> leaf.minY + leaf.maxY);
        private static final Comparator<Leaf> BY_Z = Comparator.comparingDouble(leaf -> leaf.minZ + leaf.maxZ);

        static Leaf forPage(GeometryReflectionTerrainPage page, Allocation lease, int x, int y, int z, int kind) {
            var b = page.bounds();
            return new Leaf(lowerFloat(x + (double) b.minX()), lowerFloat(y + (double) b.minY()),
                    lowerFloat(z + (double) b.minZ()), upperFloat(x + (double) b.maxX()),
                    upperFloat(y + (double) b.maxY()), upperFloat(z + (double) b.maxZ()),
                    x, y, z, lease == null ? MISSING_PAGE : Math.toIntExact(lease.offset / VECTOR_BYTES), kind);
        }

        static Leaf unknownSection(int x, int y, int z) {
            // Sodium stores positions within [-8, 24) of the owner section.
            return new Leaf(x - 8, y - 8, z - 8, x + 24, y + 24, z + 24, x, y, z, MISSING_PAGE, UNKNOWN);
        }

        Leaf asUnknown() {
            return new Leaf(minX, minY, minZ, maxX, maxY, maxZ, x, y, z, MISSING_PAGE, UNKNOWN);
        }

        static Leaf unionUnknown(Leaf a, Leaf b) {
            if (a == null) return b;
            return new Leaf(Math.min(a.minX, b.minX), Math.min(a.minY, b.minY), Math.min(a.minZ, b.minZ),
                    Math.max(a.maxX, b.maxX), Math.max(a.maxY, b.maxY), Math.max(a.maxZ, b.maxZ),
                    a.x, a.y, a.z, MISSING_PAGE, UNKNOWN);
        }
    }
}
