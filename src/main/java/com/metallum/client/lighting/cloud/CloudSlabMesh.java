package com.metallum.client.lighting.cloud;

import net.minecraft.client.renderer.CloudRenderer;

import java.nio.ByteBuffer;

/** Occupied vanilla cloud cells with recessed edges and two deeper interior steps. */
public final class CloudSlabMesh {
    public static final int FACE_BYTES = 4;
    public static final float MAX_EXTENSION = 16.0f;

    private static final int DOWN = 0;
    private static final int UP = 1;
    private static final int NORTH = 2;
    private static final int SOUTH = 3;
    private static final int WEST = 4;
    private static final int EAST = 5;
    private static final int STEP = 8;
    private static final int INSIDE = 16;
    private static final int FLAT = 32;

    private final int width;
    private final int height;
    private final byte[] topology;

    public CloudSlabMesh(CloudRenderer.TextureData texture) {
        this.width = texture.width();
        this.height = texture.height();
        this.topology = new byte[this.width * this.height];
        long[] cells = texture.cells();
        for (int z = 0; z < this.height; z++) {
            for (int x = 0; x < this.width; x++) {
                int index = index(x, z);
                if (cells[index] == 0L) {
                    this.topology[index] = -1;
                    continue;
                }
                int edges = (cells[index(x, z - 1)] == 0L ? 1 : 0)
                        | (cells[index(x, z + 1)] == 0L ? 2 : 0)
                        | (cells[index(x - 1, z)] == 0L ? 4 : 0)
                        | (cells[index(x + 1, z)] == 0L ? 8 : 0);
                int depth = 0;
                if (edges == 0) {
                    int diagonals = (cells[index(x - 1, z - 1)] != 0L ? 1 : 0)
                            + (cells[index(x + 1, z - 1)] != 0L ? 1 : 0)
                            + (cells[index(x - 1, z + 1)] != 0L ? 1 : 0)
                            + (cells[index(x + 1, z + 1)] != 0L ? 1 : 0);
                    depth = diagonals == 4 ? 2 : diagonals >= 2 ? 1 : 0;
                }
                this.topology[index] = (byte) (edges | depth << 4);
            }
        }
    }

    public static int visibleRadius(int vanillaRadius, boolean styled) {
        // The fragment fade reaches zero at 81% of the configured maximum.
        // Allow two extra cells for a camera anywhere inside its current cloud cell.
        return styled ? Math.min(vanillaRadius, (int) (0.81f * vanillaRadius) + 2) : vanillaRadius;
    }

    public static int bufferSize(int radius) {
        // A horizontal face and at most one side for each horizontal axis per cell.
        // Inside the slab there may be two horizontal faces and six near-camera interior faces.
        return FACE_BYTES * (4 * (2 * radius + 1) * (2 * radius + 1) + 54);
    }

    public void build(ByteBuffer out, int centerX, int centerZ, int radius, boolean extrude, int cameraSide, int maximumDepth) {
        for (int ring = 0; ring <= 2 * radius; ring++) {
            for (int x = -ring; x <= ring; x++) {
                int z = ring - Math.abs(x);
                if (x * x + z * z > radius * radius) {
                    continue;
                }
                if (z != 0) {
                    writeCell(out, centerX, centerZ, x, -z, extrude, cameraSide, maximumDepth);
                }
                writeCell(out, centerX, centerZ, x, z, extrude, cameraSide, maximumDepth);
            }
        }
    }

    private void writeCell(ByteBuffer out, int centerX, int centerZ, int x, int z, boolean extrude, int cameraSide, int maximumDepth) {
        int u = centerX + x;
        int v = centerZ + z;
        int cell = appearance(u, v, maximumDepth);
        if (cell < 0) {
            return;
        }
        if (!extrude) {
            putFace(out, x, z, DOWN | FLAT, cell);
            return;
        }
        if (cameraSide <= 0) {
            putFace(out, x, z, DOWN, cell);
        }
        if (cameraSide >= 0) {
            putFace(out, x, z, UP, cell);
        }
        if (z > 0) {
            writeSide(out, x, z, NORTH, cell, appearance(u, v - 1, maximumDepth), cameraSide);
        } else if (z < 0) {
            writeSide(out, x, z, SOUTH, cell, appearance(u, v + 1, maximumDepth), cameraSide);
        }
        if (x > 0) {
            writeSide(out, x, z, WEST, cell, appearance(u - 1, v, maximumDepth), cameraSide);
        } else if (x < 0) {
            writeSide(out, x, z, EAST, cell, appearance(u + 1, v, maximumDepth), cameraSide);
        }
        if (cameraSide == 0 && Math.abs(x) <= 1 && Math.abs(z) <= 1) {
            for (int direction = DOWN; direction <= EAST; direction++) {
                // Inner faces only help the camera when it is inside this cell. Shared sides
                // between equally deep neighbors stay closed without drawing internal walls.
                if (direction < NORTH || (cell & (1 << (direction - NORTH))) != 0) {
                    putFace(out, x, z, direction | INSIDE, cell);
                }
            }
        }
    }

    private static void writeSide(ByteBuffer out, int x, int z, int direction, int cell, int neighbor, int cameraSide) {
        if (neighbor < 0) {
            putFace(out, x, z, direction, cell);
        } else if (cameraSide <= 0 && (cell >>> 4) > (neighbor >>> 4)) {
            putFace(out, x, z, direction | STEP, cell | (neighbor >>> 4) << 6);
        }
    }

    private int appearance(int x, int z, int maximumDepth) {
        int cell = this.topology[index(x, z)];
        return cell < 0 ? -1 : (cell & 15) | Math.min(maximumDepth, cell >>> 4) << 4;
    }

    private int index(int x, int z) {
        return Math.floorMod(z, this.height) * this.width + Math.floorMod(x, this.width);
    }

    private static void putFace(ByteBuffer out, int x, int z, int flags, int appearance) {
        out.put((byte) (x >> 1)).put((byte) (z >> 1))
                .put((byte) (flags | (x & 1) << 7 | (z & 1) << 6)).put((byte) appearance);
    }
}
