package com.metallum.client.renderer.style;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Immutable parsed Adobe {@code .cube} 3D LUT asset.
 * Grid entries are stored in standard {@code .cube} axis order: R varies fastest, then G, then B
 * ({@code (b * size * size + g * size + r) * 3}).
 */
public final class CubeLut {
    public enum SourceLayer {
        BUILTIN,
        RESOURCE_PACK,
        USER
    }

    private final String id;
    private final String title;
    private final SourceLayer sourceLayer;
    private final int size;
    private final float[] domainMin;
    private final float[] domainMax;
    private final float[] rgbData;
    private final long cacheKey;
    private final Path userFilePath;

    public CubeLut(
            final String id,
            final String title,
            final SourceLayer sourceLayer,
            final int size,
            final float[] domainMin,
            final float[] domainMax,
            final float[] rgbData,
            final long cacheKey,
            final Path userFilePath
    ) {
        this.id = Objects.requireNonNull(id, "id").strip();
        this.title = (title == null || title.isBlank()) ? this.id : title.strip();
        this.sourceLayer = Objects.requireNonNull(sourceLayer, "sourceLayer");
        if (size < CubeLutParser.MIN_SIZE || size > CubeLutParser.MAX_SIZE) {
            throw new IllegalArgumentException("Unsupported LUT_3D_SIZE: " + size);
        }
        Objects.requireNonNull(domainMin, "domainMin");
        Objects.requireNonNull(domainMax, "domainMax");
        Objects.requireNonNull(rgbData, "rgbData");
        if (domainMin.length != 3 || domainMax.length != 3) {
            throw new IllegalArgumentException("LUT domain vectors must have length 3");
        }
        int expectedLength = size * size * size * 3;
        if (rgbData.length != expectedLength) {
            throw new IllegalArgumentException("Expected " + expectedLength + " floats, found " + rgbData.length);
        }
        this.size = size;
        this.domainMin = domainMin.clone();
        this.domainMax = domainMax.clone();
        this.rgbData = rgbData.clone();
        this.cacheKey = cacheKey;
        this.userFilePath = userFilePath;
    }

    public String id() { return id; }
    public String title() { return title; }
    public SourceLayer sourceLayer() { return sourceLayer; }
    public int size() { return size; }
    public long cacheKey() { return cacheKey; }
    public Path userFilePath() { return userFilePath; }

    public float domainMinR() { return domainMin[0]; }
    public float domainMinG() { return domainMin[1]; }
    public float domainMinB() { return domainMin[2]; }
    public float domainMaxR() { return domainMax[0]; }
    public float domainMaxG() { return domainMax[1]; }
    public float domainMaxB() { return domainMax[2]; }

    /** Returns a defensive copy of flattened RGB data in R-fastest, G-middle, B-slowest order. */
    public float[] rgbDataCopy() {
        return rgbData.clone();
    }

    public int texelCount() {
        return size * size * size;
    }

    public boolean isBuiltInLayer() {
        return sourceLayer == SourceLayer.BUILTIN;
    }

    /** Evaluates trilinear lookup on CPU (mirrors Metal texture3d linear sampling for tests). */
    public void sampleTrilinear(final float rIn, final float gIn, final float bIn, final float[] outRgb) {
        float u = clamp01((rIn - domainMin[0]) / Math.max(domainMax[0] - domainMin[0], 1.0e-5f));
        float v = clamp01((gIn - domainMin[1]) / Math.max(domainMax[1] - domainMin[1], 1.0e-5f));
        float w = clamp01((bIn - domainMin[2]) / Math.max(domainMax[2] - domainMin[2], 1.0e-5f));

        float maxIdx = size - 1.0f;
        float fx = u * maxIdx;
        float fy = v * maxIdx;
        float fz = w * maxIdx;

        int x0 = (int) Math.floor(fx);
        int y0 = (int) Math.floor(fy);
        int z0 = (int) Math.floor(fz);
        int x1 = Math.min(x0 + 1, size - 1);
        int y1 = Math.min(y0 + 1, size - 1);
        int z1 = Math.min(z0 + 1, size - 1);

        float tx = fx - x0;
        float ty = fy - y0;
        float tz = fz - z0;

        for (int c = 0; c < 3; c++) {
            float c000 = at(x0, y0, z0, c);
            float c100 = at(x1, y0, z0, c);
            float c010 = at(x0, y1, z0, c);
            float c110 = at(x1, y1, z0, c);
            float c001 = at(x0, y0, z1, c);
            float c101 = at(x1, y0, z1, c);
            float c011 = at(x0, y1, z1, c);
            float c111 = at(x1, y1, z1, c);

            float c00 = c000 + (c100 - c000) * tx;
            float c10 = c010 + (c110 - c010) * tx;
            float c01 = c001 + (c101 - c001) * tx;
            float c11 = c011 + (c111 - c011) * tx;

            float c0 = c00 + (c10 - c00) * ty;
            float c1 = c01 + (c11 - c01) * ty;
            outRgb[c] = c0 + (c1 - c0) * tz;
        }
    }

    private float at(final int r, final int g, final int b, final int c) {
        return rgbData[((b * size + g) * size + r) * 3 + c];
    }

    private static float clamp01(final float v) {
        return Float.isFinite(v) ? Math.clamp(v, 0.0f, 1.0f) : 0.0f;
    }
}
