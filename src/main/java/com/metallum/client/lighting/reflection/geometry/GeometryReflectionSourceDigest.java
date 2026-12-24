package com.metallum.client.lighting.reflection.geometry;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Buffers the canonical little-endian accepted-source byte stream before hashing. */
final class GeometryReflectionSourceDigest {
    private final MessageDigest digest;
    private final byte[] buffer = new byte[8192];
    private int position;

    GeometryReflectionSourceDigest() {
        try {
            this.digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    void updateInt(int value) {
        if (this.position == this.buffer.length) flush();
        this.buffer[this.position++] = (byte) value;
        this.buffer[this.position++] = (byte) (value >>> 8);
        this.buffer[this.position++] = (byte) (value >>> 16);
        this.buffer[this.position++] = (byte) (value >>> 24);
    }

    void updateLong(long value) {
        updateInt((int) value);
        updateInt((int) (value >>> 32));
    }

    byte[] digest() {
        flush();
        return this.digest.digest();
    }

    private void flush() {
        if (this.position != 0) {
            this.digest.update(this.buffer, 0, this.position);
            this.position = 0;
        }
    }
}
