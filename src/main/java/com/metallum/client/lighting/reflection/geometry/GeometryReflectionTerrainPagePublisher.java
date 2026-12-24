package com.metallum.client.lighting.reflection.geometry;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.LongSupplier;
import java.util.function.LongFunction;
import com.metallum.Metallum;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrays;
import it.unimi.dsi.fastutil.longs.LongComparator;
import net.minecraft.core.SectionPos;

/** Owns accepted, section-local sources independently of the render frame and monolithic packet. */
public final class GeometryReflectionTerrainPagePublisher {
    static final int HORIZONTAL_MARGIN = 3;
    static final int VERTICAL_MARGIN = 1;
    public static final int INDEX_MARGIN = 1;
    private static final int ORDINARY_LEADING_MARGIN = 8;
    private static final int MAX_EARLY_ORDINARY_PENDING = 12;
    private static final int MAX_OUTER_ORDINARY_PENDING = 12;
    static final int OWNER_DISCOVERY_LOOKUPS = 48;
    static final int OUTER_OWNER_DISCOVERY_LOOKUPS = 24;
    private static final int OWNER_DISCOVERY_MARGIN = 3;
    private static final int OUTER_OWNER_DISCOVERY_MARGIN = 7;
    private static final int WIDTH = GeometryReflectionRangeConfig.WIDTH_XZ_SECTIONS;
    private static final int HEIGHT = GeometryReflectionRangeConfig.WIDTH_Y_SECTIONS;
    private static final int PRELOAD_WIDTH = WIDTH + HORIZONTAL_MARGIN * 2;
    private static final int PRELOAD_HEIGHT = HEIGHT + VERTICAL_MARGIN * 2;
    private static final int LEADING_ORDINARY_SLOTS = 3;
    private static final int MAX_LEADING_OWNERS = 2 * (ORDINARY_LEADING_MARGIN + 1)
            * (WIDTH + 2 * INDEX_MARGIN) * PRELOAD_HEIGHT;
    private static final int MAX_CELLS = PRELOAD_WIDTH * PRELOAD_WIDTH * PRELOAD_HEIGHT * 2;
    private static final int PREPARERS = 2;
    private static final long PAGE_BUDGET = 192L * 1024 * 1024;
    private static final long QUEUE_BUDGET = 48L * 1024 * 1024;
    private static final long REACQUIRE_MOTION_NANOS = 750_000_000L;
    private static final long RECHECK_NANOS = 150_000_000L;
    private static final long VANILLA_OWNER_RECHECK_NANOS = 1_500_000_000L;
    private static final long TICKET_TIMEOUT_NANOS = 750_000_000L;
    private static final boolean SOURCE_RECEIPTS = Boolean.getBoolean("metallum.geometryReflection.pageSourceReceipts");
    private static final float[][] EMPTY = new float[0][];

    public record Frame(Object worldIdentity, long atlasEpoch, long revision, int originX, int originY,
            int originZ, List<Cell> cells) {
        public Frame { cells = List.copyOf(cells); }
    }

    public record Preload(long key, Object expectedOwner, boolean allowBuiltOwner) { }

    /** Known null pages are empty. Omitted cells have no source proof. */
    public record Cell(long key, boolean terrainKnown, boolean chestKnown, GeometryReflectionTerrainPage terrain,
            GeometryReflectionTerrainPage chest, List<UnknownBounds> unknownBounds) {
        public Cell { unknownBounds = List.copyOf(unknownBounds); }
    }

    /** Conservative closed world-block bounds for every unresolved source in the cell, when proven. */
    public record UnknownBounds(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) { }

    public record BoundsTicket(Object world, long atlas, long key, Object owner, int submitTime) { }

    public record BoundsReceipt(BoundsTicket ticket, UnknownBounds bounds) { }

    private record AcceptedBounds(Object owner, UnknownBounds bounds) { }

    public enum UnavailableSource { CLIENT_COLUMN, PHYSICAL_SECTION, SODIUM_OWNER, VANILLA_OWNER }

    public static final class Ticket {
        private final Object world, owner, authority, ownerEpoch;
        private final String previousIntersections;
        private final long key, issuedNanos;
        private final int submitTime;
        private final boolean priorOutputMayChange, detached, outerOrdinary;
        private boolean finished;
        private Ticket(Object world, long key, Object owner, Object authority, Object ownerEpoch,
                String previousIntersections, int submitTime, boolean priorOutputMayChange, long now, boolean detached,
                boolean outerOrdinary) {
            this.world = world; this.key = key; this.owner = owner; this.authority = authority;
            this.ownerEpoch = ownerEpoch;
            this.previousIntersections = previousIntersections;
            this.submitTime = submitTime;
            this.priorOutputMayChange = priorOutputMayChange;
            this.issuedNanos = now;
            this.detached = detached;
            this.outerOrdinary = outerOrdinary;
        }
        public long key() { return key; }
        public int submitTime() { return submitTime; }
        boolean needsPreparedPage(String intersections) {
            return priorOutputMayChange || previousIntersections == null || !previousIntersections.equals(intersections);
        }
    }

    /** The producer transfers immutable CPU triangle arrays from its exact accepted output. */
    public record Capture(Ticket ticket, float[][] triangles, boolean valid, String contentSignature,
            String intersectionSignature, UnknownBounds bounds, GeometryReflectionTerrainPage prepared,
            GeometryReflectionScene.Lease lease) {
        public void release() { if (lease != null) lease.release(); }
    }

    private static final class Source {
        boolean known;
        boolean detached;
        Object owner;
        String content, intersections;
        GeometryReflectionTerrainPage page;
        Build build;
    }

    private static final class Resident {
        AcceptedBounds acceptedBounds;
        final long key;
        final Source terrain = new Source(), chest = new Source();
        Object terrainAuthority = new Object(), ownerEpoch = new Object(), taskOwner;
        boolean terrainEverAccepted, terrainNeedsRecapture, chestObservedUnknown;
        Ticket ticket, detachedTicket;
        int latestIssuedTime = Integer.MIN_VALUE, latestUploadedTime = Integer.MIN_VALUE;
        long retryAfter, touched, detachedDeferred, rejectedRank = -1L, rejectedBytes;
        UnavailableSource unavailableSource;
        float[][] chestIdentity;
        Resident(long key) { this.key = key; }
    }

    private record Build(Resident cell, Source source, float[][] triangles, String content, String intersections,
            UnknownBounds narrowBounds, long rawBytes) { }

    private final Executor workers;
    private final LongSupplier nanoTime;
    private final long pageBudget;
    private static final int RX = WIDTH / 2 + INDEX_MARGIN, RY = HEIGHT / 2 + INDEX_MARGIN;
    private final long[] protectedBytes = new long[2 * RX * RX + RY * RY + 1];
    private boolean budgetDirty = true;
    private final Long2ObjectOpenHashMap<Resident> residents = new Long2ObjectOpenHashMap<>();
    // Only used inside synchronized preload(). No boxed keys for the full margin scan.
    private final long[] missing = new long[PRELOAD_WIDTH * PRELOAD_WIDTH * PRELOAD_HEIGHT];
    private final LongComparator preloadOrder = this::comparePreload;
    private final Map<Long, Preload> leadingOwners = new HashMap<>();
    private final ArrayDeque<Long> ownerDiscovery = new ArrayDeque<>();
    private final ArrayDeque<Long> outerOwnerDiscovery = new ArrayDeque<>();
    private DiscoveryBand discoveredBand;
    private IndexedField restoredBoundsField;
    private final List<Build> queued = new ArrayList<>();
    private Object world;
    private long atlas, revision, pageBytes, queueBytes, touch, detachedDeferrals;
    private boolean positioned;
    private int ox, oy, oz, priorityX, priorityY, priorityZ, inFlight;
    private int motionX, motionZ, lastStepX, lastStepZ, sourceViewDistance;
    private long lastStepTime, admissionRank;
    private Frame frame;
    private Frame previousReceipt;
    private long nextReceipt, terrainAccepted, terrainReused, terrainBuilt, chestBuilt, coldEvictions,
            unavailableObservations, sourceRevocations, ownerRetirements, columnRetirements,
            pageEvictions, pageAdmissionRejections;

    GeometryReflectionTerrainPagePublisher() {
        this(Executors.newFixedThreadPool(PREPARERS, task -> {
            Thread thread = new Thread(task, "Metallum reflection page preparation");
            thread.setDaemon(true);
            return thread;
        }));
    }

    GeometryReflectionTerrainPagePublisher(Executor workers) {
        this(workers, System::nanoTime, PAGE_BUDGET);
    }

    GeometryReflectionTerrainPagePublisher(Executor workers, LongSupplier nanoTime, long pageBudget) {
        this.workers = workers;
        this.nanoTime = nanoTime;
        this.pageBudget = pageBudget;
    }

    synchronized void reset(Object identity, long atlasEpoch) {
        if (SOURCE_RECEIPTS) for (Resident cell : residents.values())
            detachedReceipt(cell, "world_or_atlas_reset");
        world = identity;
        atlas = atlasEpoch;
        residents.clear();
        leadingOwners.clear();
        ownerDiscovery.clear();
        outerOwnerDiscovery.clear();
        discoveredBand = null;
        restoredBoundsField = null;
        sourceViewDistance = 0;
        for (Build build : queued) queueBytes -= build.rawBytes();
        queued.clear();
        pageBytes = 0;
        detachedDeferrals = 0;
        positioned = false;
        lastStepX = lastStepZ = 0;
        previousReceipt = null;
        nextReceipt = 0;
        changed();
    }

    synchronized void center(Object identity, long atlasEpoch, int x, int y, int z, int leadX, int leadZ) {
        center(identity, atlasEpoch, x, y, z, leadX, leadZ, 0);
    }

    synchronized void center(Object identity, long atlasEpoch, int x, int y, int z, int leadX, int leadZ,
            int viewDistance) {
        if (world != identity || atlas != atlasEpoch) reset(identity, atlasEpoch);
        sourceViewDistance = viewDistance;
        int hintX = Integer.signum(leadX - x - WIDTH / 2);
        int hintZ = Integer.signum(leadZ - z - WIDTH / 2);
        int dx = positioned ? x - ox : 0, dz = positioned ? z - oz : 0;
        long now = nanoTime.getAsLong();
        if (Math.abs(dx) > 2 || Math.abs(dz) > 2) {
            lastStepX = lastStepZ = hintX = hintZ = 0;
        } else if (dx != 0 || dz != 0) {
            lastStepX = Integer.signum(dx);
            lastStepZ = Integer.signum(dz);
            lastStepTime = now;
        }
        // Per-frame prediction can legitimately reset on a slow frame. Nearby section
        // crossings still give a world-space direction, including immediately after reversal.
        if ((lastStepX != 0 || lastStepZ != 0) && now - lastStepTime <= REACQUIRE_MOTION_NANOS
                && (hintX == 0 && hintZ == 0 || hintX * lastStepX + hintZ * lastStepZ < 0)) {
            hintX = lastStepX;
            hintZ = lastStepZ;
        }
        boolean moved = !positioned || x != ox || y != oy || z != oz;
        boolean headingChanged = hintX != motionX || hintZ != motionZ;
        if (moved || headingChanged) admissionRank++;
        motionX = hintX; motionZ = hintZ;
        priorityX = x + WIDTH / 2 + motionX;
        priorityY = y + HEIGHT / 2;
        priorityZ = z + WIDTH / 2 + motionZ;
        if (moved) {
            budgetDirty = true;
            positioned = true;
            ox = x; oy = y; oz = z;
            changed();
        }
        if ((moved || headingChanged) && !leadingOwners.isEmpty())
            leadingOwners.keySet().removeIf(key -> leadingPreloadRank(key) == Long.MAX_VALUE);
    }

    synchronized Ticket begin(Object identity, long atlasEpoch, long key, Object owner, int submitTime, long now) {
        if (world != identity || atlas != atlasEpoch || owner == null) return null;
        long earliestRank = Long.MIN_VALUE;
        boolean outerOrdinary = false;
        if (!withinCapture(key)) {
            earliestRank = leadingOrdinaryRank(key);
            outerOrdinary = earliestRank == Long.MAX_VALUE;
            if (outerOrdinary) earliestRank = outerOrdinaryRank(key);
            if (earliestRank == Long.MAX_VALUE || earlyOrdinaryBudgetFull(key, now, outerOrdinary)) return null;
        }
        Resident cell = resident(key, earliestRank);
        if (cell == null) return null;
        if (cell.taskOwner != null && cell.taskOwner != owner) clearTerrain(cell, "ordinary_owner_replaced");
        if (admissionBlocked(cell)) return null;
        cell.detachedDeferred = 0;
        cell.taskOwner = owner;
        boolean unresolved = cell.latestIssuedTime > cell.latestUploadedTime || cell.terrain.build != null;
        cell.latestIssuedTime = Math.max(cell.latestIssuedTime, submitTime);
        cell.ticket = new Ticket(identity, key, owner, cell.terrainAuthority, cell.ownerEpoch,
                cell.terrain.intersections, submitTime, unresolved, now, false, outerOrdinary);
        return cell.ticket;
    }

    synchronized BoundsTicket beginBounds(Object identity, long atlasEpoch, long key, Object owner, int submitTime) {
        if (!positioned || world != identity || atlas != atlasEpoch || owner == null
                || boundsRank(key) == Long.MAX_VALUE) return null;
        return new BoundsTicket(identity, atlasEpoch, key, owner, submitTime);
    }

    synchronized boolean visibleBoundsCurrent(BoundsTicket ticket, Object identity, long key, Object owner, int submitTime) {
        return ticket.world() == world && identity == world && ticket.atlas() == atlas
                && ticket.key() == key && ticket.owner() == owner && ticket.submitTime() == submitTime;
    }

    synchronized Ticket beginDetached(Object identity, long atlasEpoch, long key, Object owner, int submitTime, long now) {
        if (world != identity || atlas != atlasEpoch || owner == null || !withinCapture(key)) return null;
        Resident cell = resident(key);
        if (cell == null || cell.detachedTicket != null || cell.terrain.known || cell.terrain.build != null
                || cell.latestUploadedTime != Integer.MIN_VALUE || admissionBlocked(cell)) return null;
        cell.detachedDeferred = 0;
        cell.detachedTicket = new Ticket(identity, key, owner, cell.terrainAuthority, cell.ownerEpoch,
                null, submitTime, false, now, true, false);
        return cell.detachedTicket;
    }

    synchronized boolean current(Ticket ticket, Object owner, long key) {
        return visibleCaptureCurrent(ticket, owner, key) && residents.get(key).terrainAuthority == ticket.authority;
    }

    /** A superseded edit cannot certify the new source revision. Its exact bytes can
     * still follow a same-owner raster upload if Sodium itself selects that output. */
    synchronized boolean visibleCaptureCurrent(Ticket ticket, Object owner, long key) {
        if (ticket == null || ticket.world != world || ticket.owner != owner || ticket.key != key) return false;
        Resident cell = residents.get(key);
        if (ticket.detached) return cell != null && !ticket.finished && cell.detachedTicket == ticket
                && cell.terrainAuthority == ticket.authority && cell.latestUploadedTime == Integer.MIN_VALUE;
        return cell != null && !ticket.finished && cell.ownerEpoch == ticket.ownerEpoch && cell.taskOwner == owner;
    }

    synchronized void discard(Ticket ticket) {
        if (ticket == null || !visibleCaptureCurrent(ticket, ticket.owner, ticket.key)) return;
        Resident cell = residents.get(ticket.key);
        ticket.finished = true;
        if (cell.ticket == ticket) cell.ticket = null;
        if (cell.detachedTicket == ticket) cell.detachedTicket = null;
    }

    synchronized boolean acceptDetached(Capture capture, Object owner) {
        Ticket ticket = capture.ticket();
        if (!ticket.detached || !current(ticket, owner, ticket.key)) return false;
        Resident cell = residents.get(ticket.key);
        discard(ticket);
        if (!capture.valid() || capture.prepared() == null && capture.triangles().length != 0) return false;
        Source terrain = cell.terrain;
        if (capture.prepared() == null) {
            publish(cell, terrain, null, capture.contentSignature(), capture.intersectionSignature());
        } else if (!publishWithinBudget(cell, terrain, capture.prepared(), capture.contentSignature(),
                capture.intersectionSignature())) return false;
        cell.terrainEverAccepted = true;
        cell.terrainNeedsRecapture = cell.taskOwner != null;
        cell.retryAfter = 0;
        cell.unavailableSource = null;
        terrain.owner = owner;
        terrain.detached = true;
        if (SOURCE_RECEIPTS) terrainAccepted++;
        return true;
    }

    synchronized BoundsReceipt accept(Capture capture, Object owner) {
        Ticket ticket = capture.ticket();
        if (ticket.detached || !visibleCaptureCurrent(ticket, owner, ticket.key)) return null;
        Resident cell = residents.get(ticket.key);
        if (ticket.submitTime <= cell.latestUploadedTime) return null;
        cell.latestUploadedTime = ticket.submitTime;
        removeLeadingOwner(ticket.key, owner);
        setAcceptedBounds(cell, null);
        ticket.finished = true;
        if (cell.ticket == ticket) cell.ticket = null;
        detachedReceipt(cell, capture.valid() ? "ordinary_accepted" : "ordinary_capture_invalid");
        cell.detachedTicket = null;
        cell.terrain.detached = false;
        cell.terrainNeedsRecapture = cell.terrainAuthority != ticket.authority;
        if (!capture.valid()) {
            // An accepted replacement whose bytes were not captured cannot certify the old surface.
            clear(cell, cell.terrain);
            cell.retryAfter = nanoTime.getAsLong() + RECHECK_NANOS;
            return null;
        }
        var bounds = new BoundsReceipt(new BoundsTicket(world, atlas, ticket.key, owner, ticket.submitTime),
                capture.bounds());
        if (SOURCE_RECEIPTS) terrainAccepted++;
        Source terrain = cell.terrain;
        boolean additive = !cell.terrainEverAccepted;
        cell.terrainEverAccepted = true;
        if (terrain.build != null && Objects.equals(terrain.build.content(), capture.contentSignature())) {
            if (SOURCE_RECEIPTS) terrainReused++;
            return bounds;
        }
        if (terrain.known && Objects.equals(terrain.content, capture.contentSignature())) {
            if (SOURCE_RECEIPTS) terrainReused++;
            terrain.owner = owner;
            cancel(terrain);
            return bounds;
        }
        if (capture.prepared() != null || terrain.known && !Objects.equals(terrain.intersections, capture.intersectionSignature())) {
            // Forward raster has just selected this output. Its capture contains the
            // complete local tree if this visible section's geometry really changed.
            cancel(terrain);
            terrain.owner = owner;
            if (capture.prepared() == null && capture.triangles().length == 0) {
                publish(cell, terrain, null, capture.contentSignature(), capture.intersectionSignature());
            } else if (capture.prepared() == null) {
                // An initially cold task may have been issued before another accepted
                // result supplied this cell's first page. Its raw accepted bytes remain reusable.
                clear(cell, terrain);
                terrain.owner = owner;
                submit(cell, terrain, capture.triangles(), capture.contentSignature(), capture.intersectionSignature(), null);
            } else if (!publishWithinBudget(cell, terrain, capture.prepared(),
                    capture.contentSignature(), capture.intersectionSignature())) {
                clear(cell, terrain);
                cell.retryAfter = nanoTime.getAsLong() + RECHECK_NANOS;
            }
            return bounds;
        }
        terrain.owner = owner;
        submit(cell, terrain, capture.triangles(), capture.contentSignature(), capture.intersectionSignature(),
                additive ? capture.bounds() : null);
        return bounds;
    }

    synchronized boolean air(Object identity, long atlasEpoch, long key) {
        if (identity != world || atlasEpoch != atlas || !withinCapture(key)) return false;
        Resident cell = resident(key);
        if (cell == null) return false;
        if (!cell.terrain.known && cell.latestUploadedTime != Integer.MIN_VALUE) return false;
        if (cell.terrain.known && (cell.terrain.page != null || cell.taskOwner != null)) return false;
        clearTerrain(cell, "loaded_air");
        cell.terrainEverAccepted = true;
        cell.terrain.owner = null;
        submit(cell, cell.terrain, EMPTY, "air", "air", null);
        return true;
    }

    synchronized void invalidateTerrain(Object identity, long key) {
        Resident cell = identity == world ? residents.get(key) : null;
        if (cell != null) {
            if (SOURCE_RECEIPTS && cell.terrain.known) sourceRevocations++;
            markTerrainDirty(cell);
        }
    }

    synchronized void invalidateDetachedHalo(Object identity, long key) {
        invalidateDetachedHalo(identity, key, "mesh_input");
    }

    synchronized void invalidateDetachedHalo(Object identity, long key, String reason) {
        if (identity != world) return;
        int x = SectionPos.x(key), y = SectionPos.y(key), z = SectionPos.z(key);
        for (int dz = -1; dz <= 1; dz++)
            for (int dy = -1; dy <= 1; dy++)
                for (int dx = -1; dx <= 1; dx++)
                    revokeDetached(residents.get(SectionPos.asLong(x + dx, y + dy, z + dz)), reason);
    }

    synchronized boolean detachedResident(Object identity, long key, Object owner) {
        Resident cell = identity == world ? residents.get(key) : null;
        return cell != null && cell.terrain.known && cell.terrain.detached && cell.terrain.owner == owner;
    }

    synchronized void revokeDetached(Object identity, long key, Object owner) {
        if (detachedResident(identity, key, owner)) revokeDetached(residents.get(key), "input_revalidation");
    }

    private void revokeDetached(Resident cell, String reason) {
        if (cell == null) return;
        detachedReceipt(cell, reason);
        cell.detachedTicket = null;
        cell.detachedDeferred = 0;
        if (!cell.terrain.detached) return;
        if (SOURCE_RECEIPTS && cell.terrain.known) sourceRevocations++;
        clear(cell, cell.terrain);
        cell.retryAfter = 0;
        cell.unavailableSource = null;
        cell.terrainNeedsRecapture = true;
    }

    synchronized void retire(Object identity, long key, Object owner) {
        if (identity != world) return;
        removeLeadingOwner(key, owner);
        Resident cell = residents.get(key);
        if (cell == null) return;
        if (owner == null || cell.taskOwner == owner || cell.terrain.owner == owner
                || cell.acceptedBounds != null && cell.acceptedBounds.owner() == owner) {
            if (SOURCE_RECEIPTS && cell.terrain.known) ownerRetirements++;
            clearTerrain(cell, "ordinary_owner_retired");
        }
    }

    synchronized void uncaptured(Object identity, long key, Object owner, boolean empty, int submitTime) {
        uncaptured(identity, key, owner, empty, submitTime, null);
    }

    synchronized BoundsReceipt uncaptured(Object identity, long key, Object owner, boolean empty, int submitTime,
            BoundsReceipt receipt) {
        if (identity != world) return null;
        removeLeadingOwner(key, owner);
        boolean exactBounds = receipt != null && visibleBoundsCurrent(receipt.ticket(), identity, key, owner, submitTime);
        boolean emptySource = empty || exactBounds && receipt.bounds() == null;
        Resident cell = residents.get(key);
        if (cell == null) {
            long rank = exactBounds ? boundsRank(key) : emptySource && withinCapture(key) ? Long.MIN_VALUE : Long.MAX_VALUE;
            if (rank != Long.MAX_VALUE) cell = resident(key, rank);
        }
        if (cell == null) return exactBounds ? receipt : null;
        if (cell.taskOwner != null && cell.taskOwner != owner || submitTime <= cell.latestUploadedTime) return null;
        cell.latestUploadedTime = submitTime;
        detachedReceipt(cell, "ordinary_uncaptured");
        cell.detachedTicket = null;
        cell.terrain.detached = false;
        setAcceptedBounds(cell, exactBounds && !emptySource ? new AcceptedBounds(owner, receipt.bounds()) : null);
        if (SOURCE_RECEIPTS && exactBounds && "MEASURE".equals(GeometryReflectionTraceDiagnostic.phase))
            Metallum.LOGGER.info("GEOMETRY_REFLECTION_ACCEPTED_BOUNDS frame={} key={},{},{} submit={} empty={} bounds={}",
                    GeometryReflectionTraceDiagnostic.frame, SectionPos.x(key), SectionPos.y(key), SectionPos.z(key),
                    submitTime, emptySource, receipt.bounds());
        if (emptySource) {
            cancel(cell.terrain);
            cell.terrain.owner = owner;
            cell.terrainEverAccepted = true;
            cell.terrainNeedsRecapture |= cell.ticket != null;
            publish(cell, cell.terrain, null, "air", "air");
        } else {
            clear(cell, cell.terrain);
            cell.terrainNeedsRecapture = true;
        }
        return exactBounds ? receipt : null;
    }

    synchronized void restoreAcceptedBounds(Object identity, long key, Object owner, BoundsReceipt receipt) {
        if (receipt == null) return;
        var evidence = receipt.ticket();
        if (!visibleBoundsCurrent(evidence, identity, key, owner, evidence.submitTime())) return;
        long rank = boundsRank(key);
        if (rank == Long.MAX_VALUE) return;
        Resident cell = resident(key, rank);
        if (cell == null || cell.terrain.known || cell.taskOwner != null && cell.taskOwner != owner
                || cell.latestUploadedTime > evidence.submitTime()) return;
        cell.latestUploadedTime = evidence.submitTime();
        if (receipt.bounds() == null) {
            cancel(cell.terrain);
            cell.terrain.owner = owner;
            cell.terrainEverAccepted = true;
            publish(cell, cell.terrain, null, "air", "air");
        } else {
            setAcceptedBounds(cell, new AcceptedBounds(owner, receipt.bounds()));
        }
    }

    synchronized void restoreIndexedBounds(Object identity, LongFunction<BoundsReceipt> currentBounds) {
        if (identity != world || !positioned) return;
        var field = new IndexedField(ox, oy, oz);
        if (field.equals(restoredBoundsField)) return;
        for (int z = oz - INDEX_MARGIN; z < oz + WIDTH + INDEX_MARGIN; z++)
            for (int y = oy - INDEX_MARGIN; y < oy + HEIGHT + INDEX_MARGIN; y++)
                for (int x = ox - INDEX_MARGIN; x < ox + WIDTH + INDEX_MARGIN; x++) {
                    if (restoredBoundsField != null && restoredBoundsField.contains(x, y, z)) continue;
                    long key = SectionPos.asLong(x, y, z);
                    Resident cell = residents.get(key);
                    if (cell != null && (cell.terrain.known || cell.acceptedBounds != null)) continue;
                    var bounds = currentBounds.apply(key);
                    if (bounds != null) restoreAcceptedBounds(identity, key, bounds.ticket().owner(), bounds);
                }
        restoredBoundsField = field;
    }

    private record IndexedField(int x, int y, int z) {
        boolean contains(int sx, int sy, int sz) {
            return sx >= x - INDEX_MARGIN && sx < x + WIDTH + INDEX_MARGIN
                    && sy >= y - INDEX_MARGIN && sy < y + HEIGHT + INDEX_MARGIN
                    && sz >= z - INDEX_MARGIN && sz < z + WIDTH + INDEX_MARGIN;
        }
    }

    synchronized void invalidateTerrainRange(Object identity, int minX, int minY, int minZ,
            int maxX, int maxY, int maxZ) {
        if (identity != world) return;
        for (Resident cell : residents.values()) {
            long key = cell.key;
            if (SectionPos.x(key) >= minX && SectionPos.x(key) <= maxX
                    && SectionPos.y(key) >= minY && SectionPos.y(key) <= maxY
                    && SectionPos.z(key) >= minZ && SectionPos.z(key) <= maxZ) {
                if (SOURCE_RECEIPTS && cell.terrain.known) sourceRevocations++;
                markTerrainDirty(cell);
            } else if ((cell.terrain.detached || cell.detachedTicket != null)
                    && SectionPos.x(key) >= (long)minX - 1 && SectionPos.x(key) <= (long)maxX + 1
                    && SectionPos.y(key) >= (long)minY - 1 && SectionPos.y(key) <= (long)maxY + 1
                    && SectionPos.z(key) >= (long)minZ - 1 && SectionPos.z(key) <= (long)maxZ + 1) {
                revokeDetached(cell, "mesh_input_range");
            }
        }
    }

    synchronized void column(Object identity, int x, int z) {
        if (identity != world) return;
        if (!leadingOwners.isEmpty())
            for (int y = oy - VERTICAL_MARGIN; y < oy + HEIGHT + VERTICAL_MARGIN; y++)
                leadingOwners.remove(SectionPos.asLong(x, y, z));
        var entries = residents.values().iterator();
        while (entries.hasNext()) {
            Resident cell = entries.next();
            if (SectionPos.x(cell.key) != x || SectionPos.z(cell.key) != z) {
                if (Math.abs((long)SectionPos.x(cell.key) - x) <= 1 && Math.abs((long)SectionPos.z(cell.key) - z) <= 1)
                    revokeDetached(cell, "halo_column_change");
                continue;
            }
            if (SOURCE_RECEIPTS && cell.terrain.known) columnRetirements++;
            clearTerrain(cell, "center_column_change");
            clearChest(cell);
            entries.remove();
        }
    }

    synchronized void unavailable(Object identity, long key, long now, UnavailableSource reason) {
        if (identity != world || !withinCapture(key)) return;
        Resident cell = resident(key);
        if (cell == null) return;
        if (SOURCE_RECEIPTS) unavailableObservations++;
        clearTerrain(cell, reason.name());
        cell.unavailableSource = reason;
        cell.retryAfter = now + (reason == UnavailableSource.VANILLA_OWNER
                ? VANILLA_OWNER_RECHECK_NANOS : RECHECK_NANOS);
    }

    synchronized void deferDetachedBudget(Object identity, long key) {
        if (identity != world || !withinCapture(key)) return;
        Resident cell = resident(key);
        if (cell == null || cell.terrain.known || cell.terrain.build != null
                || cell.ticket != null || cell.detachedTicket != null || admissionBlocked(cell)) return;
        if (cell.detachedDeferred == 0) cell.detachedDeferred = ++detachedDeferrals;
        cell.unavailableSource = null;
        cell.retryAfter = 0;
    }

    synchronized void sodiumColumnReady(Object identity, int x, int z, LongFunction<Object> currentUnbuiltOwner) {
        if (identity != world || !positioned) return;
        boolean near = inside(SectionPos.asLong(x, oy, z), HORIZONTAL_MARGIN, VERTICAL_MARGIN);
        boolean leading = leadingPreloadRank(SectionPos.asLong(x, oy, z)) != Long.MAX_VALUE;
        if (!near && !leading) return;
        for (int y = oy - VERTICAL_MARGIN; y < oy + HEIGHT + VERTICAL_MARGIN; y++) {
            long key = SectionPos.asLong(x, y, z);
            Resident cell = residents.get(key);
            if (near && cell != null && (cell.unavailableSource == UnavailableSource.SODIUM_OWNER || cell.terrain.detached)) {
                cell.unavailableSource = null;
                cell.retryAfter = 0;
                if (cell.terrain.detached) cell.terrainNeedsRecapture = true;
            }
            if (leading && (leadingOwners.size() < MAX_LEADING_OWNERS || leadingOwners.containsKey(key))) {
                Object owner = currentUnbuiltOwner.apply(key);
                if (owner != null) leadingOwners.put(key, new Preload(key, owner, false));
            }
        }
    }

    synchronized void retireLeadingOwner(Object identity, long key, Object owner) {
        if (identity == world) removeLeadingOwner(key, owner);
    }

    private void removeLeadingOwner(long key, Object owner) {
        Preload previous = leadingOwners.get(key);
        if (previous != null && (owner == null || previous.expectedOwner() == owner)) leadingOwners.remove(key);
    }

    private record DiscoveryBand(int x, int y, int z, int dx, int dz) {
        boolean includes(long key, int margin) {
            int sy = SectionPos.y(key);
            if (sy < y - VERTICAL_MARGIN || sy >= y + HEIGHT + VERTICAL_MARGIN) return false;
            int sx = SectionPos.x(key), sz = SectionPos.z(key);
            return inBand((sx - x - WIDTH / 2) * dx, margin) && sz >= z - INDEX_MARGIN && sz < z + WIDTH + INDEX_MARGIN
                    || inBand((sz - z - WIDTH / 2) * dz, margin) && sx >= x - INDEX_MARGIN && sx < x + WIDTH + INDEX_MARGIN;
        }
    }

    private static boolean inBand(int forward, int margin) {
        return forward >= WIDTH / 2 && forward <= WIDTH / 2 + margin;
    }

    synchronized void discoverLeadingOwners(Object identity, LongFunction<Object> currentReadyOwner) {
        discoverLeadingOwners(identity, currentReadyOwner, null);
    }

    synchronized void discoverLeadingOwners(Object identity, LongFunction<Object> currentReadyOwner,
            LongFunction<Object> currentUnbuiltReadyOwner) {
        if (identity != world || !positioned) return;
        var band = new DiscoveryBand(ox, oy, oz, motionX, motionZ);
        if (!band.equals(discoveredBand)) {
            var near = new ArrayList<Long>();
            var outer = new ArrayList<Long>();
            for (long key : ownerDiscovery) if (band.includes(key, OWNER_DISCOVERY_MARGIN)) near.add(key);
            for (long key : outerOwnerDiscovery)
                if (band.includes(key, OUTER_OWNER_DISCOVERY_MARGIN) && !band.includes(key, OWNER_DISCOVERY_MARGIN))
                    outer.add(key);
            int radius = currentUnbuiltReadyOwner == null ? OWNER_DISCOVERY_MARGIN : OUTER_OWNER_DISCOVERY_MARGIN;
            for (int depth = WIDTH / 2; depth <= WIDTH / 2 + radius; depth++) {
                int x = ox + WIDTH / 2 + motionX * depth, z = oz + WIDTH / 2 + motionZ * depth;
                for (int y = oy - VERTICAL_MARGIN; y < oy + HEIGHT + VERTICAL_MARGIN; y++) {
                    if (motionX != 0) for (int across = oz - INDEX_MARGIN; across < oz + WIDTH + INDEX_MARGIN; across++)
                        enqueueDiscovered(band, near, outer, SectionPos.asLong(x, y, across));
                    if (motionZ != 0) for (int across = ox - INDEX_MARGIN; across < ox + WIDTH + INDEX_MARGIN; across++) {
                        long key = SectionPos.asLong(across, y, z);
                        boolean inXStrip = inBand((across - ox - WIDTH / 2) * motionX, radius)
                                && z >= oz - INDEX_MARGIN && z < oz + WIDTH + INDEX_MARGIN;
                        if (!inXStrip) enqueueDiscovered(band, near, outer, key);
                    }
                }
            }
            var ordering = Comparator.comparingLong(this::leadingPreloadRank).thenComparingLong(Long::longValue);
            near.sort(ordering);
            outer.sort(ordering);
            ownerDiscovery.clear();
            ownerDiscovery.addAll(near);
            outerOwnerDiscovery.clear();
            outerOwnerDiscovery.addAll(outer);
            discoveredBand = band;
        }
        long now = nanoTime.getAsLong();
        int checked = discoverReadyOwners(ownerDiscovery, currentReadyOwner, OWNER_DISCOVERY_LOOKUPS, now, true);
        if (currentUnbuiltReadyOwner != null)
            discoverReadyOwners(outerOwnerDiscovery, currentUnbuiltReadyOwner,
                    OUTER_OWNER_DISCOVERY_LOOKUPS + OWNER_DISCOVERY_LOOKUPS - checked, now, false);
    }

    private int discoverReadyOwners(ArrayDeque<Long> candidates, LongFunction<Object> currentReadyOwner,
            int limit, long now, boolean allowBuilt) {
        int checked = 0;
        while (checked < limit && !candidates.isEmpty()) {
            long key = candidates.removeFirst();
            checked++;
            Preload existing = leadingOwners.get(key);
            if (existing != null && (!allowBuilt || existing.allowBuiltOwner())
                    || !eligibleForPreload(residents.get(key), now)
                    || existing == null && leadingOwners.size() >= MAX_LEADING_OWNERS) continue;
            Object owner = currentReadyOwner.apply(key);
            if (owner != null) leadingOwners.put(key, new Preload(key, owner, allowBuilt));
        }
        return checked;
    }

    private void enqueueDiscovered(DiscoveryBand band, List<Long> near, List<Long> outer, long key) {
        boolean isNear = band.includes(key, OWNER_DISCOVERY_MARGIN);
        boolean previousNear = discoveredBand != null && discoveredBand.includes(key, OWNER_DISCOVERY_MARGIN);
        if (isNear) {
            if (!previousNear) near.add(key);
        } else if (previousNear || discoveredBand == null || !discoveredBand.includes(key, OUTER_OWNER_DISCOVERY_MARGIN)) {
            outer.add(key);
        }
    }

    synchronized void invalidateChest(Object identity, long key) {
        Resident cell = identity == world ? residents.get(key) : null;
        if (cell != null) clearChest(cell);
    }

    synchronized void invalidateChestMaterial() {
        for (Resident cell : residents.values())
            if (cell.chestIdentity != null && cell.chestIdentity.length != 0) clearChest(cell);
    }

    synchronized boolean monitorChest(Object identity, long key) {
        Resident cell = identity == world ? residents.get(key) : null;
        return cell != null && cell.chestIdentity != null && cell.chestIdentity.length != 0;
    }

    synchronized boolean chestClassified(long key) {
        Resident cell = residents.get(key);
        return cell != null && cell.chestIdentity != null;
    }

    synchronized void chest(Object identity, long key, float[][] triangles) {
        if (identity != world || !withinCapture(key)) return;
        Resident cell = triangles == null ? residents.get(key) : resident(key);
        if (SOURCE_RECEIPTS && cell != null) cell.chestObservedUnknown = triangles == null;
        if (cell == null || sameTriangles(cell.chestIdentity, triangles)) return;
        clearChest(cell);
        if (triangles == null) return;
        if (triangles.length == 0) {
            cell.chestIdentity = triangles;
            publish(cell, cell.chest, null, null, null);
            return;
        }
        try {
            var page = GeometryReflectionTerrainPage.build(SectionPos.x(key), SectionPos.y(key), SectionPos.z(key), triangles);
            if (publishWithinBudget(cell, cell.chest, page, null, null)) cell.chestIdentity = triangles;
        } catch (IllegalArgumentException malformed) {
            // Invalid custom model data has no authoritative source extent.
        }
    }

    private static boolean sameTriangles(float[][] a, float[][] b) {
        if (a == b) return true;
        if (a == null || b == null || a.length != b.length) return false;
        for (int i = 0; i < a.length; i++) if (a[i] != b[i]) return false;
        return true;
    }

    synchronized List<Preload> preload(int limit, int maxPending, long now) {
        if (!positioned || limit <= 0) return List.of();
        if (queueBytes > QUEUE_BUDGET * 3 / 4) return List.of();
        int pending = 0, outsidePending = 0;
        for (Resident cell : residents.values()) {
            if (cell.ticket != null) {
                if (now - cell.ticket.issuedNanos > TICKET_TIMEOUT_NANOS) cell.ticket = null;
                else if (withinCapture(cell.key)) pending++;
                else if (!cell.ticket.outerOrdinary) outsidePending++;
            }
            if (cell.detachedTicket != null) pending++;
        }
        limit = Math.min(limit, maxPending - pending);
        if (limit <= 0) return List.of();
        List<Preload> selected = new ArrayList<>(Math.min(limit, 32));
        if (!leadingOwners.isEmpty()) {
            var leading = new ArrayList<Long>();
            for (long key : leadingOwners.keySet())
                if (eligibleForPreload(residents.get(key), now)) leading.add(key);
            leading.sort(Comparator.comparingLong(this::leadingPreloadRank).thenComparingLong(Long::longValue));
            int leadingLimit = Math.min(limit, LEADING_ORDINARY_SLOTS);
            for (long key : leading) {
                if (!withinCapture(key)) {
                    if (outsidePending >= MAX_EARLY_ORDINARY_PENDING) continue;
                    outsidePending++;
                }
                selected.add(leadingOwners.get(key));
                if (selected.size() == leadingLimit) break;
            }
            if (selected.size() == limit) return List.copyOf(selected);
        }
        int missingCount = 0;
        for (int z = oz - HORIZONTAL_MARGIN; z < oz + WIDTH + HORIZONTAL_MARGIN; z++)
            for (int y = oy - VERTICAL_MARGIN; y < oy + HEIGHT + VERTICAL_MARGIN; y++)
                for (int x = ox - HORIZONTAL_MARGIN; x < ox + WIDTH + HORIZONTAL_MARGIN; x++) {
                    long key = SectionPos.asLong(x, y, z);
                    if (eligibleForPreload(residents.get(key), now)) missing[missingCount++] = key;
                }
        LongArrays.quickSort(missing, 0, missingCount, preloadOrder);
        int leadingCount = selected.size();
        for (int index = 0; index < missingCount; index++) {
            long key = missing[index];
            boolean alreadySelected = false;
            for (int i = 0; i < leadingCount; i++) {
                if (selected.get(i).key() != key) continue;
                alreadySelected = true;
                break;
            }
            if (alreadySelected) continue;
            selected.add(new Preload(key, null, false));
            if (selected.size() == limit) break;
        }
        return List.copyOf(selected);
    }

    private int comparePreload(long a, long b) {
        if (detachedDeferrals != 0) {
            int deadline = Integer.compare(preloadDeadline(a), preloadDeadline(b));
            if (deadline != 0) return deadline;
            int order = Long.compare(deferralOrder(a), deferralOrder(b));
            if (order != 0) return order;
        }
        int rank = Long.compare(priority(a), priority(b));
        return rank != 0 ? rank : Long.compare(a, b);
    }

    /** Additional exact-owner work leaves the original eight ordinary starts and their order intact. */
    synchronized List<Preload> extraReadyPreloads(int limit, int maxPending, long now) {
        return extraReadyPreloads(limit, maxPending, now, key -> false);
    }

    synchronized List<Preload> extraReadyPreloads(int limit, int maxPending, long now,
            java.util.function.LongPredicate alreadyTried) {
        if (!positioned || limit <= 0 || queueBytes > QUEUE_BUDGET * 3 / 4) return List.of();
        limit = Math.min(limit, maxPending - pendingAdaptiveJobs(now));
        if (limit <= 0) return List.of();
        var ready = new ArrayList<Long>();
        for (long key : leadingOwners.keySet()) {
            if (!alreadyTried.test(key) && withinCapture(key) && preloadDeadline(key) <= 2
                    && eligibleForPreload(residents.get(key), now))
                ready.add(key);
        }
        ready.sort(Comparator.comparingInt(this::preloadDeadline).thenComparingLong(this::leadingPreloadRank)
                .thenComparingLong(Long::longValue));
        var selected = new ArrayList<Preload>(Math.min(limit, ready.size()));
        for (int i = 0; i < ready.size() && i < limit; i++) selected.add(leadingOwners.get(ready.get(i)));
        return List.copyOf(selected);
    }

    synchronized List<Preload> urgentReadyPreload(int maxPending, long now, LongFunction<BoundsReceipt> currentBounds) {
        return pendingAdaptiveJobs(now) >= maxPending ? List.of()
                : prioritizedReadyPreloads(now, currentBounds, key -> false, 0, 1, 1, null);
    }

    synchronized List<Preload> nextIndexReadyPreloads(int maxPending, long now, LongFunction<BoundsReceipt> currentBounds,
            java.util.function.LongPredicate alreadyTried) {
        return pendingAdaptiveJobs(now) >= maxPending ? List.of()
                : prioritizedReadyPreloads(now, currentBounds, alreadyTried, 1, 1, 3, null);
    }

    public record IndexAdvance(int x, int z) {
        public boolean skipsStrip() { return Math.abs(x) >= 2 || Math.abs(z) >= 2; }
    }

    synchronized IndexAdvance projectIndexAdvance(int x, int z) {
        if (!positioned) return new IndexAdvance(0, 0);
        return new IndexAdvance(Integer.signum(x) == motionX ? x : 0,
                Integer.signum(z) == motionZ ? z : 0);
    }

    public static int projectedSectionAdvance(double position, double displacement) {
        if (!Double.isFinite(position) || !Double.isFinite(displacement) || Math.abs(displacement) >= 32)
            return 0;
        return SectionPos.posToSectionCoord(position + displacement) - SectionPos.posToSectionCoord(position);
    }

    public static int earlySpareFringeLimit(int budget, IndexAdvance projected) {
        return projected != null && projected.skipsStrip() ? Math.max(0, Math.min(3, budget - 1)) : Math.min(1, budget);
    }

    private boolean outsideProjectedIndex(long key, IndexAdvance projected) {
        if (projected == null) return false;
        int x = SectionPos.x(key) - ox - projected.x(), z = SectionPos.z(key) - oz - projected.z();
        return x < -INDEX_MARGIN || x >= WIDTH + INDEX_MARGIN || z < -INDEX_MARGIN || z >= WIDTH + INDEX_MARGIN;
    }

    public record IndexReadyLane(List<Preload> candidates, int budget) { }

    synchronized IndexReadyLane spareIndexReadyPreloads(int deadline, int maxStarts, int maxPending, long now,
            LongFunction<BoundsReceipt> currentBounds, java.util.function.LongPredicate alreadyTried) {
        return spareIndexReadyPreloads(deadline, maxStarts, maxPending, now, currentBounds, alreadyTried, null);
    }

    synchronized IndexReadyLane spareIndexReadyPreloads(int deadline, int maxStarts, int maxPending, long now,
            LongFunction<BoundsReceipt> currentBounds, java.util.function.LongPredicate alreadyTried, IndexAdvance projected) {
        int budget = Math.min(maxStarts, maxPending - pendingAdaptiveJobs(now));
        if (budget <= 0) return new IndexReadyLane(List.of(), 0);
        return new IndexReadyLane(prioritizedReadyPreloads(now, currentBounds, alreadyTried, deadline, deadline, 3 * budget, projected),
                budget);
    }

    private record RankedPreload(Preload preload, int deadline, long rank) {
        private boolean follows(long key, int otherDeadline, long otherRank) {
            return otherDeadline < deadline || otherDeadline == deadline
                    && (otherRank < rank || otherRank == rank && key < preload.key());
        }
    }

    private List<Preload> prioritizedReadyPreloads(long now, LongFunction<BoundsReceipt> currentBounds,
            java.util.function.LongPredicate alreadyTried, int minimumDeadline, int maximumDeadline, int limit, IndexAdvance projected) {
        if (!positioned || queueBytes > QUEUE_BUDGET * 3 / 4) return List.of();

        var choices = new ArrayList<RankedPreload>(limit + 1);
        for (Preload candidate : leadingOwners.values()) {
            long key = candidate.key();
            if (alreadyTried.test(key) || outsideProjectedIndex(key, projected)) continue;
            Resident cell = residents.get(key);
            if (cell != null && (cell.terrain.known || cell.acceptedBounds != null)
                    || !withinCapture(key) || !eligibleForPreload(cell, now)) continue;
            int y = SectionPos.y(key) - oy;
            int deadline = preloadDeadline(key);
            if (y < -INDEX_MARGIN || y >= HEIGHT + INDEX_MARGIN || deadline < minimumDeadline || deadline > maximumDeadline) continue;
            long rank = leadingPreloadRank(key);
            if (rank == Long.MAX_VALUE) continue;
            int index = choices.size();
            while (index > 0 && choices.get(index - 1).follows(key, deadline, rank)) index--;
            if (index >= limit) continue;
            BoundsReceipt retained = currentBounds.apply(key);
            if (retained != null) {
                BoundsTicket evidence = retained.ticket();
                if ((cell == null || cell.latestUploadedTime <= evidence.submitTime())
                        && visibleBoundsCurrent(evidence, world, key, candidate.expectedOwner(), evidence.submitTime()))
                    continue;
            }
            choices.add(index, new RankedPreload(candidate, deadline, rank));
            if (choices.size() > limit) choices.removeLast();
        }
        return choices.stream().map(RankedPreload::preload).toList();
    }

    private int pendingAdaptiveJobs(long now) {
        int pending = 0;
        for (Resident cell : residents.values()) {
            if (cell.detachedTicket != null || cell.ticket != null && withinCapture(cell.key)
                    && now - cell.ticket.issuedNanos <= TICKET_TIMEOUT_NANOS) pending++;
        }
        return pending;
    }

    public static boolean permitsUrgentReadyStart(int queued, int busy, int workers) {
        return workers >= 2 && adaptiveReadyHeadroom(queued, busy, workers) == 0
                && (long) queued + busy < Math.min(36L, 12L + 6L * workers);
    }

    public static boolean permitsAdaptiveReadyStarts(double travel, long elapsedNanos) {
        // At least five blocks per source frame, with measured sustained travel. Camera cuts and stalls are excluded.
        return travel >= 5 && travel < 32 && elapsedNanos > 0 && elapsedNanos <= 500_000_000L
                && travel * 1.0e9 >= 24 * (double) elapsedNanos;
    }

    public static int adaptiveReadyHeadroom(int queued, int busy, int workerCount) {
        return Math.min(4, rawAdaptiveReadyHeadroom(queued, busy, workerCount));
    }

    public static int spareAdaptiveReadyHeadroom(int queued, int busy, int workerCount) {
        return Math.min(4, Math.max(0, rawAdaptiveReadyHeadroom(queued, busy, workerCount) - 4));
    }

    public static int rawAdaptiveReadyHeadroom(int queued, int busy, int workerCount) {
        if (workerCount < 2) return 0;
        int workerLimit = Math.min(24, 8 + 2 * workerCount);
        return Math.max(0, workerLimit - queued - busy);
    }

    private boolean eligibleForPreload(Resident cell, long now) {
        return cell == null || cell.ticket == null && cell.detachedTicket == null && cell.terrain.build == null
                && (!cell.terrain.known || cell.terrainNeedsRecapture) && now >= cell.retryAfter && !admissionBlocked(cell);
    }

    private long deferralOrder(long key) {
        Resident cell = residents.get(key);
        return cell != null && cell.detachedDeferred != 0 ? cell.detachedDeferred : Long.MAX_VALUE;
    }

    private int preloadDeadline(long key) {
        int x = SectionPos.x(key) - ox, z = SectionPos.z(key) - oz;
        int dx = distanceOutsideIndex(x), dz = distanceOutsideIndex(z);
        if (dx != 0 && Integer.signum(dx) != motionX || dz != 0 && Integer.signum(dz) != motionZ)
            return HORIZONTAL_MARGIN + 1;
        return Math.max(Math.abs(dx), Math.abs(dz));
    }

    private static int distanceOutsideIndex(int offset) {
        if (offset < -INDEX_MARGIN) return offset + INDEX_MARGIN;
        return Math.max(0, offset - (WIDTH + INDEX_MARGIN - 1));
    }

    synchronized Frame frame() {
        if (!positioned) return null;
        if (frame != null) return frame;
        List<Cell> cells = new ArrayList<>();
        for (int z = oz - INDEX_MARGIN; z < oz + WIDTH + INDEX_MARGIN; z++)
            for (int y = oy - INDEX_MARGIN; y < oy + HEIGHT + INDEX_MARGIN; y++)
                for (int x = ox - INDEX_MARGIN; x < ox + WIDTH + INDEX_MARGIN; x++) {
                    Resident cell = residents.get(SectionPos.asLong(x, y, z));
                    if (cell == null) continue;
                    Source terrain = cell.terrain, chest = cell.chest;
                    UnknownBounds narrow = null;
                    if (chest.known && !terrain.known) {
                        if (terrain.build != null) narrow = terrain.build.narrowBounds();
                        if (narrow == null && cell.acceptedBounds != null) narrow = cell.acceptedBounds.bounds();
                    }
                    if (terrain.known || chest.known)
                        cells.add(new Cell(cell.key, terrain.known, chest.known, terrain.page, chest.page,
                                narrow == null ? List.of() : List.of(narrow)));
                }
        frame = new Frame(world, atlas, revision, ox, oy, oz, cells);
        return frame;
    }

    synchronized void sourceReceipt(Frame current, long now) {
        if (!SOURCE_RECEIPTS || current == null || current == previousReceipt) return;
        Frame previous = previousReceipt;
        boolean moved = previous != null && (previous.originX() != ox || previous.originY() != oy || previous.originZ() != oz);
        if (!moved && nextReceipt != 0 && now - nextReceipt < 0
                && !"MEASURE".equals(GeometryReflectionTraceDiagnostic.phase)) return;
        nextReceipt = now + 250_000_000L;
        previousReceipt = current;
        Map<Long, Cell> currentCells = keyCells(current);
        Map<Long, Cell> previousCells = previous == null ? Map.of() : keyCells(previous);
        int[] completeByX = new int[WIDTH];
        int known = 0, terrainMissing = 0, chestMissing = 0, terrainTask = 0, terrainBuild = 0;
        int noCurrentCell = 0, retry = 0, trackedUnknown = 0, readyAfterLatch = 0;
        int overlap = 0, retained = 0, replaced = 0, lost = 0, gained = 0;
        var missing = new ArrayList<Long>();
        for (int z = 0; z < WIDTH; z++) for (int y = 0; y < HEIGHT; y++) for (int x = 0; x < WIDTH; x++) {
            long key = SectionPos.asLong(ox + x, oy + y, oz + z);
            Cell cell = currentCells.get(key), old = previousCells.get(key);
            boolean terrain = cell != null && cell.terrainKnown(), chest = cell != null && cell.chestKnown();
            if (terrain && chest) { known++; completeByX[x]++; }
            else missing.add(key);
            if (!chest) chestMissing++;
            if (!terrain) {
                terrainMissing++;
                String state = terrainState(residents.get(key), now);
                switch (state) {
                    case "task", "detached_task" -> terrainTask++;
                    case "build" -> terrainBuild++;
                    case "absent" -> noCurrentCell++;
                    case "retry" -> retry++;
                    case "ready_after_latch" -> readyAfterLatch++;
                    default -> trackedUnknown++;
                }
            }
            if (previous == null || !insideFrame(key, previous)) continue;
            overlap++;
            if (old != null && old.terrainKnown()) {
                if (!terrain) lost++;
                else if (old.terrain() == cell.terrain()) retained++;
                else replaced++;
            } else if (terrain) gained++;
        }
        var widthRow = new StringJoiner(",");
        for (int count : completeByX) widthRow.add(Integer.toString(count));
        var near = new StringJoiner(";");
        missing.sort(Comparator.comparingLong(this::priority));
        for (int i = 0; i < Math.min(missing.size(), 10); i++) {
            long key = missing.get(i);
            Cell cell = currentCells.get(key);
            Resident source = residents.get(key);
            String state = cell != null && cell.terrainKnown() ? "ready" : terrainState(source, now);
            if ("retry".equals(state) && source.unavailableSource != null) state += "-" + source.unavailableSource;
            String chest = cell != null && cell.chestKnown() ? "ready" : source == null ? "absent"
                    : source.chest.build != null ? "build" : source.chestObservedUnknown ? "unverified" : "uncensused";
            near.add(SectionPos.x(key) + "," + SectionPos.y(key) + "," + SectionPos.z(key) + ":" + state + "/" + chest);
        }
        Metallum.LOGGER.info("GEOMETRY_REFLECTION_PAGE_SOURCE phase={} frame={} revision={} origin={},{},{} lead={},{} known={} terrain_missing={} chest_missing={} terrain_task={} terrain_build={} terrain_absent={} terrain_retry={} terrain_idle_unknown={} terrain_ready_after_latch={} overlap={} terrain_retained={} terrain_replaced={} terrain_lost={} terrain_gained={} accepted={} reused={} terrain_built={} chest_built={} evictions={} unavailable={} source_revoked={} owner_retired={} column_retired={} page_evictions={} page_admission_rejections={} queue_jobs={} queue_bytes={} cpu_page_bytes={} x_complete={} nearest_unknown={}",
                GeometryReflectionTraceDiagnostic.phase, GeometryReflectionTraceDiagnostic.frame, current.revision(),
                ox, oy, oz, priorityX, priorityZ, known, terrainMissing, chestMissing, terrainTask, terrainBuild,
                noCurrentCell, retry, trackedUnknown, readyAfterLatch, overlap, retained, replaced, lost, gained,
                terrainAccepted, terrainReused, terrainBuilt, chestBuilt, coldEvictions, unavailableObservations,
                sourceRevocations, ownerRetirements, columnRetirements, pageEvictions, pageAdmissionRejections,
                queued.size() + inFlight, queueBytes,
                pageBytes, widthRow, near);
    }

    private static Map<Long, Cell> keyCells(Frame frame) {
        Map<Long, Cell> cells = new HashMap<>(frame.cells().size() * 2);
        for (Cell cell : frame.cells()) cells.put(cell.key(), cell);
        return cells;
    }

    private static boolean insideFrame(long key, Frame frame) {
        int x = SectionPos.x(key) - frame.originX(), y = SectionPos.y(key) - frame.originY();
        int z = SectionPos.z(key) - frame.originZ();
        return x >= 0 && x < WIDTH && y >= 0 && y < HEIGHT && z >= 0 && z < WIDTH;
    }

    private static String terrainState(Resident source, long now) {
        if (source == null) return "absent";
        if (source.terrain.known) return "ready_after_latch";
        if (source.terrain.build != null) return "build";
        if (source.ticket != null) return "task";
        if (source.detachedTicket != null) return "detached_task";
        if (source.detachedDeferred != 0) return "deferred_budget";
        if (now < source.retryAfter) return "retry";
        return "idle_unknown";
    }

    private Resident resident(long key) {
        return resident(key, Long.MIN_VALUE);
    }

    private Resident resident(long key, long admissionPriority) {
        Resident cell = residents.get(key);
        if (cell == null) {
            if (residents.size() >= MAX_CELLS && !evictColdMetadata(admissionPriority)) return null;
            cell = new Resident(key);
            residents.put(key, cell);
        }
        cell.touched = ++touch;
        return cell;
    }

    private boolean evictColdMetadata(long admissionPriority) {
        Resident victim = null;
        long worst = Long.MIN_VALUE;
        for (Resident entry : residents.values()) {
            if (inIndex(entry.key)) continue;
            long rank = residencyRank(entry.key);
            if (rank <= admissionPriority) continue;
            if (victim == null || rank > worst || rank == worst && entry.touched < victim.touched) {
                victim = entry;
                worst = rank;
            }
        }
        if (victim == null) return false;
        evict(victim);
        return true;
    }

    private void evict(Resident victim) {
        if (SOURCE_RECEIPTS) {
            coldEvictions++;
            if (residentPageBytes(victim) != 0) pageEvictions++;
        }
        clearTerrain(victim, "residency_budget");
        clearChest(victim);
        residents.remove(victim.key);
    }

    private static long residentPageBytes(Resident cell) {
        return bytes(cell.terrain.page) + bytes(cell.chest.page);
    }

    // Preloads can never evict the indexed field. Within it, a dense canopy can
    // exhaust the whole cache. Prefer the actual camera section and its neighbours
    // over distant pages, independently of look direction and motion prediction.
    private long pageRank(long key) {
        return inIndex(key) ? Long.MIN_VALUE + distanceSquared(key) : residencyRank(key);
    }

    private int distanceSquared(long key) {
        int dx = SectionPos.x(key) - (ox + WIDTH / 2);
        int dy = SectionPos.y(key) - (oy + HEIGHT / 2);
        int dz = SectionPos.z(key) - (oz + WIDTH / 2);
        return dx * dx + dy * dy + dz * dz;
    }

    private long reclaimableBytes(Resident cell) {
        return inIndex(cell.key) ? bytes(cell.terrain.page) : residentPageBytes(cell);
    }

    private boolean reservePageBudget(Resident cell, Source source, long packedBytes) {
        long shortfall = pageBytes - bytes(source.page) + packedBytes - pageBudget;
        if (shortfall <= 0) return true;
        long incoming = pageRank(cell.key);
        long recoverable = 0;
        var victims = new ArrayList<Resident>();
        for (Resident entry : residents.values()) {
            if (entry == cell || pageRank(entry.key) <= incoming) continue;
            long bytes = reclaimableBytes(entry);
            if (bytes == 0) continue;
            victims.add(entry);
            recoverable += bytes;
        }
        // Reject peripheral work without disrupting any cached source if its entire
        // allocation cannot be covered by empty capacity and worse resident pages.
        if (recoverable < shortfall) return false;
        victims.sort(Comparator.comparingLong((Resident entry) -> pageRank(entry.key)).reversed()
                .thenComparingLong(entry -> entry.touched));
        for (Resident victim : victims) {
            long released = reclaimableBytes(victim);
            shortfall -= released;
            if (inIndex(victim.key)) {
                // Keep the owner, upload ordering, chest and pending raster ticket.
                // Only the evicted terrain becomes unknown until a fresh capture.
                if (SOURCE_RECEIPTS) pageEvictions++;
                clear(victim, victim.terrain);
                victim.rejectedRank = admissionRank;
                victim.rejectedBytes = released;
            } else {
                evict(victim);
            }
            if (shortfall <= 0) break;
        }
        return true;
    }

    private boolean admissionBlocked(Resident cell) {
        if (cell.rejectedRank != admissionRank || cell.terrain.known) return false;
        long headroom = pageBudget - pageBytes;
        // A small change elsewhere (e.g. a single quad) does not make a rejected
        // multi-megabyte page fit. Camera and mesh changes reset the rejection.
        if (headroom >= cell.rejectedBytes) return false;
        if (!inIndex(cell.key)) return true;
        // Free space alone is insufficient: a farther page may have taken
        // space that a closer page just released. Share one prefix sum across
        // all rejected cells until indexed residency changes again.
        if (budgetDirty) {
            Arrays.fill(protectedBytes, 0L);
            for (Resident entry : residents.values()) {
                if (!inIndex(entry.key)) continue;
                protectedBytes[0] += bytes(entry.chest.page);
                protectedBytes[distanceSquared(entry.key)] += bytes(entry.terrain.page);
            }
            for (int i = 1; i < protectedBytes.length; i++) protectedBytes[i] += protectedBytes[i - 1];
            budgetDirty = false;
        }
        return pageBudget - protectedBytes[distanceSquared(cell.key)] < cell.rejectedBytes;
    }

    private void submit(Resident cell, Source source, float[][] triangles, String content, String intersections,
            UnknownBounds narrow) {
        if (source.build != null && source.build.narrowBounds() != null) changed(cell);
        cancel(source);
        if (triangles.length == 0) {
            publish(cell, source, null, content, intersections);
            return;
        }
        long bytes = (long)triangles.length * 176;
        if (queueBytes + bytes > QUEUE_BUDGET) return;
        Build build = new Build(cell, source, triangles, content, intersections, narrow, bytes);
        source.build = build;
        if (narrow != null) changed(cell);
        queued.add(build);
        queueBytes += bytes;
        dispatch();
    }

    private void dispatch() {
        while (inFlight < PREPARERS && !queued.isEmpty()) {
            int best = 0;
            for (int i = 1; i < queued.size(); i++)
                if (priority(queued.get(i).cell.key) < priority(queued.get(best).cell.key)) best = i;
            Build build = queued.remove(best);
            inFlight++;
            workers.execute(() -> build(build));
        }
    }

    private void build(Build job) {
        GeometryReflectionTerrainPage packed = null;
        try {
            long key = job.cell.key;
            int x = SectionPos.x(key), y = SectionPos.y(key), z = SectionPos.z(key);
            packed = job.source == job.cell.terrain
                    ? GeometryReflectionTerrainPage.buildCanonical(x, y, z, job.triangles())
                    : GeometryReflectionTerrainPage.build(x, y, z, job.triangles());
        } catch (RuntimeException invalidMesh) {
            // An invalid source remains unknown and can be recaptured.
        } finally {
            complete(job, packed);
        }
    }

    private synchronized void complete(Build job, GeometryReflectionTerrainPage packed) {
        inFlight--;
        queueBytes -= job.rawBytes();
        Resident cell = job.cell();
        Source source = job.source();
        if (residents.get(cell.key) == cell && source.build == job) {
            source.build = null;
            if (job.narrowBounds() != null) changed(cell);
            if (packed != null) publishWithinBudget(cell, source, packed, job.content(), job.intersections());
            if (!source.known) {
                cell.retryAfter = nanoTime.getAsLong() + RECHECK_NANOS;
                if (source == cell.chest) cell.chestIdentity = null;
            }
        }
        dispatch();
    }

    private boolean publishWithinBudget(Resident cell, Source source, GeometryReflectionTerrainPage packed,
            String content, String intersections) {
        if (!reservePageBudget(cell, source, packed.byteLength())) {
            if (SOURCE_RECEIPTS) pageAdmissionRejections++;
            if (source == cell.terrain) {
                cell.rejectedRank = admissionRank;
                cell.rejectedBytes = packed.byteLength();
            }
            return false;
        }
        if (SOURCE_RECEIPTS) {
            if (source == cell.terrain) terrainBuilt++;
            else chestBuilt++;
        }
        publish(cell, source, packed, content, intersections);
        return true;
    }

    private void publish(Resident cell, Source source, GeometryReflectionTerrainPage page,
            String content, String intersections) {
        if (!source.known || source.page != page) changed(cell);
        long delta = bytes(page) - bytes(source.page);
        pageBytes += delta;
        if (delta != 0 && inIndex(cell.key)) budgetDirty = true;
        source.known = true;
        if (source == cell.terrain) cell.rejectedRank = -1L;
        source.page = page;
        source.content = content;
        source.intersections = intersections;
    }

    private void clearTerrain(Resident cell, String reason) {
        detachedReceipt(cell, reason);
        setAcceptedBounds(cell, null);
        clear(cell, cell.terrain);
        cell.terrainAuthority = new Object();
        cell.ownerEpoch = new Object();
        cell.taskOwner = null;
        cell.ticket = null;
        cell.detachedTicket = null;
        cell.detachedDeferred = 0;
        cell.latestIssuedTime = cell.latestUploadedTime = Integer.MIN_VALUE;
        cell.retryAfter = 0;
        cell.unavailableSource = null;
        cell.rejectedRank = -1L;
        cell.terrainNeedsRecapture = false;
    }

    private void markTerrainDirty(Resident cell) {
        revokeDetached(cell, "mesh_input");
        // Ordinary terrain still draws the last accepted mesh until its replacement upload.
        if (!cell.terrain.known) clear(cell, cell.terrain);
        else cancel(cell.terrain);
        cell.terrainAuthority = new Object();
        cell.ticket = null;
        cell.retryAfter = 0;
        cell.unavailableSource = null;
        cell.rejectedRank = -1L;
        cell.terrainNeedsRecapture = true;
    }

    private void clearChest(Resident cell) {
        clear(cell, cell.chest);
        cell.chestIdentity = null;
    }

    private void setAcceptedBounds(Resident cell, AcceptedBounds bounds) {
        if (!Objects.equals(cell.acceptedBounds, bounds)) changed(cell);
        cell.acceptedBounds = bounds;
    }

    private void detachedReceipt(Resident cell, String reason) {
        if (SOURCE_RECEIPTS && (cell.terrain.detached || cell.detachedTicket != null))
            Metallum.LOGGER.info("GEOMETRY_REFLECTION_DETACHED_RETIRE key={} page={} ticket={} reason={} source_revision={} ns={}",
                    cell.key, cell.terrain.detached, cell.detachedTicket != null, reason, revision, System.nanoTime());
    }

    private void clear(Resident cell, Source source) {
        if (source.known || source.build != null && source.build.narrowBounds() != null) changed(cell);
        cancel(source);
        if (source.page != null && inIndex(cell.key)) budgetDirty = true;
        pageBytes -= bytes(source.page);
        source.known = false;
        source.detached = false;
        source.owner = null;
        source.page = null;
        source.content = null;
        source.intersections = null;
    }

    private void cancel(Source source) {
        if (source.build != null && queued.remove(source.build)) queueBytes -= source.build.rawBytes();
        source.build = null;
    }

    private void changed(Resident cell) { if (inIndex(cell.key)) changed(); }

    private void changed() { revision++; frame = null; }

    private static long bytes(GeometryReflectionTerrainPage page) { return page == null ? 0 : page.byteLength(); }

    private long priority(long key) {
        int sx = SectionPos.x(key), sz = SectionPos.z(key);
        long x = sx - priorityX, y = SectionPos.y(key) - priorityY, z = sz - priorityZ;
        long score = x * x + 2 * y * y + z * z + (inIndex(key) ? 0 : 128);
        // Keep near-field priority and give the next two strips and their cross-lanes
        // enough preparation time before the indexed field moves into them.
        return Math.min(score, directionalStrip(sx, sz, motionX, motionZ, 12, -1, HORIZONTAL_MARGIN, y));
    }

    private long residencyRank(long key) {
        if (!withinCapture(key)) return Math.min(Math.min(leadingOrdinaryRank(key), outerOrdinaryRank(key)),
                priority(key) + 1024);
        if (inIndex(key)) return priority(key);
        // Keep the first trailing strip for a likely reversal, after the leading
        // strips but ahead of unrelated side/corner work under pressure.
        return Math.min(priority(key), directionalStrip(SectionPos.x(key), SectionPos.z(key),
                -motionX, -motionZ, 40, INDEX_MARGIN + 1, HORIZONTAL_MARGIN, SectionPos.y(key) - priorityY));
    }

    private long boundsRank(long key) {
        return withinCapture(key) ? Long.MIN_VALUE : Math.min(leadingOrdinaryRank(key), outerOrdinaryRank(key));
    }

    /** Only collect outputs Sodium already scheduled in the direction of travel. */
    private long leadingOrdinaryRank(long key) {
        if (!positioned || motionX == 0 && motionZ == 0) return Long.MAX_VALUE;
        int y = SectionPos.y(key) - oy;
        if (y < -VERTICAL_MARGIN || y >= HEIGHT + VERTICAL_MARGIN) return Long.MAX_VALUE;
        return directionalStrip(SectionPos.x(key), SectionPos.z(key), motionX, motionZ, 36,
                HORIZONTAL_MARGIN + 1, ORDINARY_LEADING_MARGIN, SectionPos.y(key) - priorityY);
    }

    private long outerOrdinaryRank(long key) {
        if (!positioned || motionX == 0 && motionZ == 0 || sourceViewDistance <= WIDTH / 2) return Long.MAX_VALUE;
        int y = SectionPos.y(key) - oy;
        if (y < -VERTICAL_MARGIN || y >= HEIGHT + VERTICAL_MARGIN) return Long.MAX_VALUE;
        int dx = (SectionPos.x(key) - ox - WIDTH / 2) * motionX;
        int dz = (SectionPos.z(key) - oz - WIDTH / 2) * motionZ;
        if (Math.max(dx, dz) > sourceViewDistance) return Long.MAX_VALUE;
        // Wide-view stock work belongs behind the original forward and trailing ranks.
        return directionalStrip(SectionPos.x(key), SectionPos.z(key), motionX, motionZ, 256,
                ORDINARY_LEADING_MARGIN + 1, sourceViewDistance - WIDTH / 2 + 1, SectionPos.y(key) - priorityY);
    }

    private long leadingPreloadRank(long key) {
        if (!positioned) return Long.MAX_VALUE;
        int y = SectionPos.y(key) - oy;
        if (y < -VERTICAL_MARGIN || y >= HEIGHT + VERTICAL_MARGIN) return Long.MAX_VALUE;
        return directionalStrip(SectionPos.x(key), SectionPos.z(key), motionX, motionZ, 0,
                0, ORDINARY_LEADING_MARGIN, SectionPos.y(key) - priorityY);
    }

    private boolean earlyOrdinaryBudgetFull(long key, long now, boolean outerOrdinary) {
        int pending = 0;
        int limit = outerOrdinary ? MAX_OUTER_ORDINARY_PENDING : MAX_EARLY_ORDINARY_PENDING;
        for (Resident cell : residents.values())
            if (cell.key != key && cell.ticket != null && cell.ticket.outerOrdinary == outerOrdinary
                    && !withinCapture(cell.key) && now - cell.ticket.issuedNanos <= TICKET_TIMEOUT_NANOS)
                if (++pending >= limit) return true;
        return false;
    }

    private long directionalStrip(int sx, int sz, int dx, int dz, int base, int firstDepth, int lastDepth, long y) {
        long score = Long.MAX_VALUE;
        if (dx != 0 && sz >= oz - INDEX_MARGIN && sz < oz + WIDTH + INDEX_MARGIN) {
            int depth = dx > 0 ? sx - (ox + WIDTH - 1) : ox - sx;
            long across = sz - priorityZ;
            if (depth >= firstDepth && depth <= lastDepth)
                score = base + 3L * (depth - firstDepth) + across * across + 2 * y * y;
        }
        if (dz != 0 && sx >= ox - INDEX_MARGIN && sx < ox + WIDTH + INDEX_MARGIN) {
            int depth = dz > 0 ? sz - (oz + WIDTH - 1) : oz - sz;
            long across = sx - priorityX;
            if (depth >= firstDepth && depth <= lastDepth)
                score = Math.min(score, base + 3L * (depth - firstDepth) + across * across + 2 * y * y);
        }
        return score;
    }

    private boolean inIndex(long key) { return positioned && inside(key, INDEX_MARGIN, INDEX_MARGIN); }

    private boolean withinCapture(long key) { return !positioned || inside(key, HORIZONTAL_MARGIN, VERTICAL_MARGIN); }

    private boolean inside(long key, int marginXZ, int marginY) {
        int x = SectionPos.x(key) - ox, y = SectionPos.y(key) - oy, z = SectionPos.z(key) - oz;
        return x >= -marginXZ && x < WIDTH + marginXZ && y >= -marginY && y < HEIGHT + marginY
                && z >= -marginXZ && z < WIDTH + marginXZ;
    }
}
