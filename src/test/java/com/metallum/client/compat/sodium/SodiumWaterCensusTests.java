package com.metallum.client.compat.sodium;

import java.nio.ByteBuffer;

public final class SodiumWaterCensusTests {
    private static void require(boolean condition) { if (!condition) throw new AssertionError(); }
    private static void testWaterOnlyProof() {
        int stride = SodiumLightSidecarPacking.GEOMETRY_VERTEX_STRIDE;
        ByteBuffer mesh = ByteBuffer.allocateDirect(8 * stride + 6);
        mesh.position(3).limit(3 + 8 * stride);
        int first = mesh.position() + 18;
        for (int i = 0; i < 8; i++) mesh.put(first + i * stride, (byte) 0x83);
        int shift = 2 * SodiumWaterCensus.BITS_PER_PASS;
        int water = SodiumWaterCensus.classifyPass(mesh.asReadOnlyBuffer(), true, 2);
        require(SodiumWaterCensus.isWaterOnly(water | SodiumWaterCensus.WETTABLE));
        require(((water >>> shift) & SodiumWaterCensus.UNKNOWN) == SodiumWaterCensus.WATER);
        require(SodiumWaterCensus.classify(mesh, true) == SodiumWaterCensus.WATER);
        require(!SodiumWaterCensus.isWaterOnly(SodiumWaterCensus.classifyPass(mesh, false, 2)));
        require(!SodiumWaterCensus.isWaterOnly(SodiumWaterCensus.classifyPass(null, true, 2)));
        require(!SodiumWaterCensus.isWaterOnly(SodiumWaterCensus.classifyPass(mesh, true, 6)));
        require(!SodiumWaterCensus.isWaterOnly(SodiumWaterCensus.UNKNOWN_PASSES));
        require(!SodiumWaterCensus.isWaterOnly(SodiumWaterCensus.WATER << shift));
        for (int bytes : new int[]{0, stride, 3 * stride, 4 * stride + 1}) {
            ByteBuffer incomplete = mesh.slice(3, bytes);
            require(!SodiumWaterCensus.isWaterOnly(SodiumWaterCensus.classifyPass(incomplete, true, 2)));
        }
        for (int i : new int[]{0, 3, 7}) {
            int offset = first + i * stride;
            for (int tag : new int[]{0, 0x03, 0x8b, 0x86, 0x8e, 0x96}) {
                mesh.put(offset, (byte) tag);
                int mixed = SodiumWaterCensus.classifyPass(mesh, true, 2);
                require(!SodiumWaterCensus.isWaterOnly(mixed));
                require((mixed & (SodiumWaterCensus.WATER << shift)) != 0);
            }
            mesh.put(offset, (byte) 0x83);
        }
        require(mesh.position() == 3 && mesh.limit() == 3 + 8 * stride);
        Object section = new Object();
        SodiumWaterCensus.put(section, water);
        require(SodiumWaterCensus.isWaterOnly(SodiumWaterCensus.state(section)));
        // Pending uploads and duplicate outputs invalidate the previous section proof.
        SodiumWaterCensus.put(section, SodiumWaterCensus.UNKNOWN_PASSES);
        require(!SodiumWaterCensus.isWaterOnly(SodiumWaterCensus.state(section)));
        SodiumWaterCensus.put(section, water);
        SodiumWaterCensus.remove(section);
        require(!SodiumWaterCensus.isWaterOnly(SodiumWaterCensus.state(section)));
    }

    public static void main(String[] args) {
        testWaterOnlyProof();
        require(SodiumWaterCensus.state(new Object()) == SodiumWaterCensus.UNKNOWN_PASSES);
        require(SodiumWaterCensus.classify(null, true) == SodiumWaterCensus.TRANSLUCENT);
        require(SodiumWaterCensus.classify(ByteBuffer.allocate(21), false) == (SodiumWaterCensus.OPAQUE | SodiumWaterCensus.WETTABLE));
        ByteBuffer vertices = ByteBuffer.allocate(44);
        vertices.position(2).limit(42);
        vertices.put(20, (byte) 0x83);
        require(SodiumWaterCensus.classify(vertices, true) == SodiumWaterCensus.WATER);
        vertices.put(40, (byte) 0x86);
        require(SodiumWaterCensus.classify(vertices, true) == (SodiumWaterCensus.WATER | SodiumWaterCensus.GLASS));
        vertices.put(40, (byte) 0);
        require(vertices.position() == 2 && vertices.limit() == 42);
        vertices.put(20, (byte) 0x8b);
        require(SodiumWaterCensus.classify(vertices, true) == 0);
        vertices.put(20, (byte) 0x82);
        vertices.put(vertices.position() + SodiumLightSidecarPacking.SKY_LIGHT_OFFSET, (byte) 0);
        require(SodiumWaterCensus.classify(vertices, false) == SodiumWaterCensus.OPAQUE);
        vertices.put(20, (byte) 0x8e);
        require(SodiumWaterCensus.classify(vertices, true) == SodiumWaterCensus.TRANSLUCENT_ICE);
        vertices.put(20, (byte) 0x96);
        require(SodiumWaterCensus.classify(vertices, false) == SodiumWaterCensus.OPAQUE);
        vertices.put(20, (byte) 0x81);
        vertices.put(vertices.position() + SodiumLightSidecarPacking.SKY_LIGHT_OFFSET, (byte) 240);
        require(SodiumWaterCensus.classify(vertices, false) == SodiumWaterCensus.WETTABLE);
        Object section = new Object();
        SodiumWaterCensus.put(section, 0);
        require(SodiumWaterCensus.state(section) == 0);
        SodiumWaterCensus.remove(section);
        require(SodiumWaterCensus.state(section) == SodiumWaterCensus.UNKNOWN_PASSES);
        System.out.println("SODIUM_WATER_CENSUS PASS");
    }
}
