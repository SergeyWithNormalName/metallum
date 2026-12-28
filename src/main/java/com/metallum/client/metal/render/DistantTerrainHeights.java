package com.metallum.client.metal.render;

import com.metallum.Metallum;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.nio.ShortBuffer;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Snapshot DH's pooled columns while its mesher owns them. No game or GPU calls on workers. */
public final class DistantTerrainHeights {
    static final int SAMPLES = 1024 * 1024;
    // Append 8x8 water cells per page after the unchanged height window.
    // Surface Y, covered area, RGB sums and area-weighted column thickness.
    static final int WATER_CELL = 6;
    static final int WATER_PAGE = 8 * 8 * WATER_CELL;
    static final int WINDOW_SHORTS = SAMPLES + 256 * WATER_PAGE;
    private static final short[] NO_WATER = new short[WATER_PAGE];
    private static final short[] EMPTY = new short[64 * 64];
    private static final WeakHashMap<Object, World> WORLDS = new WeakHashMap<>();
    private static volatile boolean failed;

    private DistantTerrainHeights() {}

    static synchronized World world(Object level) {
        return failed ? null : WORLDS.get(level);
    }

    private static synchronized World create(Object level) {
        return WORLDS.computeIfAbsent(level, ignored -> new World());
    }

    private static final class Columns {
        static final MethodHandle LEVEL, POS, X, Z, DETAIL, MIN, POINT;
        static {
            try {
                var lookup = MethodHandles.publicLookup();
                String core = "com.seibel.distanthorizons.core.";
                Class<?> source = Class.forName(core + "dataObjects.render.ColumnRenderSource");
                Class<?> pos = Class.forName(core + "pos.DhSectionPos");
                Class<?> wrapper = Class.forName(core + "wrapperInterfaces.world.IClientLevelWrapper");
                LEVEL = lookup.unreflect(wrapper.getMethod("getWrappedMcObject"));
                MIN = lookup.unreflect(wrapper.getMethod("getMinHeight"));
                POS = lookup.unreflectGetter(source.getField("pos"));
                X = lookup.unreflect(pos.getMethod("getMinCornerBlockX", long.class));
                Z = lookup.unreflect(pos.getMethod("getMinCornerBlockZ", long.class));
                DETAIL = lookup.unreflect(source.getMethod("getDataDetailLevel"));
                POINT = lookup.unreflect(source.getMethod("getDataPoint", int.class, int.class, int.class));
            } catch (ReflectiveOperationException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }

    public static void capture(Object source, Object wrapper) {
        if (failed) return;
        try {
            int detail = (byte) Columns.DETAIL.invoke(source);
            if (detail < 0 || detail > 2) return;
            Object level = Columns.LEVEL.invoke(wrapper);
            if (level == null) return;
            int min = (int) Columns.MIN.invoke(wrapper);
            long pos = (long) Columns.POS.invoke(source);
            int x = (int) Columns.X.invoke(pos);
            int z = (int) Columns.Z.invoke(pos);
            short[] data = new short[4096];
            short[] water = null;
            // The main section is 64x64, ordered X then Z with vertical
            // samples top first. Do not inspect the cropped neighbor sources.
            for (int dx = 0; dx < 64; dx++) {
                for (int dz = 0; dz < 64; dz++) {
                    long point = (long) Columns.POINT.invoke(source, dx, dz, 0);
                    short height = pack(point, min);
                    data[dz * 64 + dx] = height;
                    if (height < 0) {
                        if (water == null) water = new short[WATER_PAGE << (2 * detail)];
                        addWater(water, detail, dx << detail, dz << detail, height, point);
                    }
                }
            }
            create(level).publish(new Tile(x >> 6, z >> 6, detail, data, water));
        } catch (Throwable failure) {
            if (failure instanceof Error error && !(error instanceof LinkageError)) throw error;
            failed = true;
            Metallum.LOGGER.warn("DH terrain heights unavailable, keeping cascade lighting", failure);
        }
    }

    static short pack(long point, int min) {
        int top = (int) (point >>> 20) & 4095;
        int material = (int) (point >>> 60);
        if (top <= ((point >>> 8) & 4095)) return 0;
        int height = top + min + 8192;
        if (height <= 0 || height >= 16384) return 0;
        // A water top identifies the receiver. The caster ignores this height.
        if (material == 12) return (short) (height | 32768);
        return (short) (height | (material == 1 ? 16384 : 0));
    }

    // Origins in 64-block tiles. Keep separate, bounded direct-mapped caches
    // for 1/2/4-block columns so a coarse parent cannot evict its children.
    // Local block coordinates, including subpages of a coarser source.
    static void addWater(short[] cells, int detail, int x, int z, short height, long point) {
        int page = ((z >> 6) << detail) + (x >> 6);
        int i = page * WATER_PAGE + (((z & 63) >> 3) * 8 + ((x & 63) >> 3)) * WATER_CELL;
        short y = (short) (height & 16383);
        if (cells[i] != 0 && cells[i] != y) {
            // Do not mix separate pools stacked on a hillside.
            cells[i] = -1;
            return;
        }
        cells[i] = y;
        // Equal areas on opposite sides of a detail boundary have equal weight.
        int area = 1 << (2 * detail);
        cells[i + 1] += area;
        cells[i + 2] += area * ((point >>> 48) & 255);
        cells[i + 3] += area * ((point >>> 40) & 255);
        cells[i + 4] += area * ((point >>> 32) & 255);
        int thickness = (int) ((point >>> 20) & 4095) - (int) ((point >>> 8) & 4095);
        cells[i + 5] += area * Math.min(thickness, 28);
    }

    record Tile(int x, int z, int detail, short[] heights, short[] water) {}

    static final class World {
        private final Object identity = new Object();
        private final AtomicReferenceArray<Tile> tiles = new AtomicReferenceArray<>(1024 + 256 + 64);
        private final AtomicLong revision = new AtomicLong();

        private static int index(int x, int z, int detail) {
            int width = 32 >> detail;
            int base = detail == 0 ? 0 : detail == 1 ? 1024 : 1280;
            return base + ((z & 31) >> detail) * width + ((x & 31) >> detail);
        }

        void publish(Tile tile) {
            tiles.set(index(tile.x, tile.z, tile.detail), tile);
            revision.incrementAndGet();
        }

        Tile find(int x, int z) {
            for (int d = 0; d <= 2; d++) {
                Tile tile = tiles.get(index(x, z, d));
                if (tile != null && (x >> d) == (tile.x >> d) && (z >> d) == (tile.z >> d)) return tile;
            }
            return null;
        }
    }

    /** One view per in-flight submit. Scrolling reuses every overlapping page. */
    static final class Window {
        private final Tile[] visible = new Tile[256];
        private final short[] expanded = new short[4096];
        private long revision = -1;
        private int left, back;
        private Object previous;

        void update(World world, int x0, int z0, ShortBuffer out, int start) {
            long version = world.revision.get();
            if (world.identity == previous && revision == version && left == x0 && back == z0) return;
            for (int z = z0; z < z0 + 16; z++) {
                for (int x = x0; x < x0 + 16; x++) {
                    int page = (z & 15) * 16 + (x & 15);
                    Tile tile = world.find(x, z);
                    if (previous != null && tile == visible[page]) continue;
                    short[] data = tile == null ? EMPTY : tile.heights;
                    if (tile != null && tile.detail > 0) {
                        int dx = (x - tile.x) * 64, dz = (z - tile.z) * 64;
                        for (int j = 0; j < 64; j++) {
                            int row = ((dz + j) >> tile.detail) * 64;
                            for (int i = 0; i < 64; i++) {
                                expanded[j * 64 + i] = data[row + ((dx + i) >> tile.detail)];
                            }
                        }
                        data = expanded;
                    }
                    out.put(start + page * 4096, data);
                    int tint = start + SAMPLES + page * WATER_PAGE;
                    if (tile == null || tile.water == null) {
                        out.put(tint, NO_WATER, 0, WATER_PAGE);
                    } else {
                        int subpage = ((z - tile.z) << tile.detail) + (x - tile.x);
                        out.put(tint, tile.water, subpage * WATER_PAGE, WATER_PAGE);
                    }
                    visible[page] = tile;
                }
            }
            previous = world.identity;
            revision = version;
            left = x0;
            back = z0;
        }
    }
}
