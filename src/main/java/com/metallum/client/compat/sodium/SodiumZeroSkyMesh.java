package com.metallum.client.compat.sodium;

import java.nio.ByteBuffer;

/** Conservative classification of the light coordinates in a completed compact mesh. */
public final class SodiumZeroSkyMesh {
    private SodiumZeroSkyMesh() {
    }

    /**
     * Returns true only for a nonempty, complete mesh whose every encoded sky
     * coordinate is the canonical zero-light coordinate. Does not change the
     * input buffer's position or limit. Invalid and unknown inputs are FULL.
     */
    public static boolean isProvenZeroSky(final ByteBuffer geometry) {
        if (geometry == null || !geometry.hasRemaining()
                || geometry.remaining() % SodiumLightSidecarPacking.GEOMETRY_VERTEX_STRIDE != 0) {
            return false;
        }
        int start = geometry.position();
        int end = geometry.limit();
        for (int offset = start; offset < end; offset += SodiumLightSidecarPacking.GEOMETRY_VERTEX_STRIDE) {
            if (Byte.toUnsignedInt(geometry.get(offset + SodiumLightSidecarPacking.SKY_LIGHT_OFFSET)) != 8) {
                return false;
            }
        }
        return true;
    }
}
