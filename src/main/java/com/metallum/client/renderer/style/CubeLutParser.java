package com.metallum.client.renderer.style;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Fault-tolerant parser for Adobe {@code .cube} 3D LUT files.
 * Supports {@code TITLE}, {@code LUT_3D_SIZE} (2..65), {@code DOMAIN_MIN}, {@code DOMAIN_MAX},
 * comments starting with {@code #}, and arbitrary whitespace. Rejects 1D LUTs, corrupted numbers,
 * invalid domains, and truncated/mismatched entry counts without crashing.
 */
public final class CubeLutParser {
    public static final int MIN_SIZE = 2;
    public static final int MAX_SIZE = 65;

    private CubeLutParser() {
    }

    public static CubeLut parse(
            final String content,
            final String id,
            final String fallbackTitle,
            final CubeLut.SourceLayer sourceLayer,
            final long cacheKey,
            final Path userFilePath
    ) {
        Objects.requireNonNull(content, "content");
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(sourceLayer, "sourceLayer");

        String title = fallbackTitle;
        int size = -1;
        float[] domainMin = {0.0f, 0.0f, 0.0f};
        float[] domainMax = {1.0f, 1.0f, 1.0f};
        float[] data = null;
        int count = 0;
        int expectedEntries = -1;

        int lineNo = 0;
        int len = content.length();
        int lineStart = 0;
        while (lineStart < len) {
            int lineEnd = content.indexOf('\n', lineStart);
            if (lineEnd < 0) {
                lineEnd = len;
            }
            lineNo++;
            String rawLine = content.substring(lineStart, lineEnd);
            lineStart = lineEnd + 1;

            // Strip optional UTF-8 BOM on line 1
            if (lineNo == 1 && !rawLine.isEmpty() && rawLine.charAt(0) == '\uFEFF') {
                rawLine = rawLine.substring(1);
            }
            int hashIdx = rawLine.indexOf('#');
            String trimmed = (hashIdx >= 0 ? rawLine.substring(0, hashIdx) : rawLine).trim();
            if (trimmed.isEmpty()) {
                continue;
            }

            if (trimmed.startsWith("TITLE")) {
                String rest = trimmed.substring("TITLE".length()).trim();
                if (rest.startsWith("\"") && rest.endsWith("\"") && rest.length() >= 2) {
                    rest = rest.substring(1, rest.length() - 1);
                }
                if (!rest.isEmpty()) {
                    title = rest;
                }
                continue;
            }
            if (trimmed.startsWith("LUT_1D_SIZE") || trimmed.startsWith("LUT_2D_SIZE")) {
                throw new IllegalArgumentException("Only 3D .cube LUTs are supported (line " + lineNo + ")");
            }
            if (trimmed.startsWith("LUT_3D_SIZE")) {
                if (size > 0) {
                    throw new IllegalArgumentException("Duplicate LUT_3D_SIZE at line " + lineNo);
                }
                String[] parts = trimmed.split("\\s+");
                if (parts.length != 2) {
                    throw new IllegalArgumentException("Invalid LUT_3D_SIZE directive at line " + lineNo);
                }
                try {
                    size = Integer.parseInt(parts[1]);
                } catch (NumberFormatException ex) {
                    throw new IllegalArgumentException("Invalid LUT_3D_SIZE integer at line " + lineNo, ex);
                }
                if (size < MIN_SIZE || size > MAX_SIZE) {
                    throw new IllegalArgumentException("LUT_3D_SIZE must be in [" + MIN_SIZE + ", " + MAX_SIZE + "]: " + size);
                }
                expectedEntries = size * size * size;
                data = new float[expectedEntries * 3];
                continue;
            }
            if (trimmed.startsWith("DOMAIN_MIN")) {
                domainMin = parseTriple(trimmed.substring("DOMAIN_MIN".length()).trim(), lineNo);
                continue;
            }
            if (trimmed.startsWith("DOMAIN_MAX")) {
                domainMax = parseTriple(trimmed.substring("DOMAIN_MAX".length()).trim(), lineNo);
                continue;
            }
            if (trimmed.startsWith("LUT_1D_INPUT_RANGE") || trimmed.startsWith("LUT_3D_INPUT_RANGE")) {
                float[] range = parsePair(trimmed.substring(trimmed.indexOf('_') > 0 ? trimmed.indexOf(' ') + 1 : 0).trim(), lineNo);
                domainMin = new float[]{range[0], range[0], range[0]};
                domainMax = new float[]{range[1], range[1], range[1]};
                continue;
            }

            // Data triple line: r g b
            if (data == null) {
                throw new IllegalArgumentException("LUT data encountered before LUT_3D_SIZE at line " + lineNo);
            }
            if (count >= expectedEntries) {
                throw new IllegalArgumentException("Too many LUT entries (expected " + expectedEntries + ") at line " + lineNo);
            }
            parseTripleInto(trimmed, data, count * 3, lineNo);
            count++;
        }

        if (size < MIN_SIZE || data == null) {
            throw new IllegalArgumentException("Missing LUT_3D_SIZE header");
        }
        if (count != expectedEntries) {
            throw new IllegalArgumentException("Incomplete .cube file: expected " + expectedEntries + " entries, found " + count);
        }
        for (int c = 0; c < 3; c++) {
            if (!(domainMax[c] > domainMin[c])) {
                throw new IllegalArgumentException("Invalid DOMAIN_MIN/DOMAIN_MAX on channel " + c);
            }
        }
        return new CubeLut(id, title, sourceLayer, size, domainMin, domainMax, data, cacheKey, userFilePath);
    }

    private static float[] parsePair(final String rest, final int lineNo) {
        String[] parts = rest.split("\\s+");
        if (parts.length != 2) {
            throw new IllegalArgumentException("Expected 2 floats at line " + lineNo);
        }
        return new float[]{parseFinite(parts[0], lineNo), parseFinite(parts[1], lineNo)};
    }

    private static float[] parseTriple(final String rest, final int lineNo) {
        float[] out = new float[3];
        parseTripleInto(rest, out, 0, lineNo);
        return out;
    }

    private static void parseTripleInto(final String line, final float[] dest, final int offset, final int lineNo) {
        int i = 0;
        int len = line.length();
        for (int c = 0; c < 3; c++) {
            while (i < len && Character.isWhitespace(line.charAt(i))) {
                i++;
            }
            if (i >= len) {
                throw new IllegalArgumentException("Expected 3 RGB floats at line " + lineNo);
            }
            int start = i;
            while (i < len && !Character.isWhitespace(line.charAt(i))) {
                i++;
            }
            dest[offset + c] = parseFinite(line.substring(start, i), lineNo);
        }
        while (i < len) {
            if (!Character.isWhitespace(line.charAt(i))) {
                throw new IllegalArgumentException("Unexpected trailing token at line " + lineNo);
            }
            i++;
        }
    }

    private static float parseFinite(final String token, final int lineNo) {
        try {
            float v = Float.parseFloat(token);
            if (!Float.isFinite(v)) {
                throw new IllegalArgumentException("Non-finite LUT float at line " + lineNo + ": " + token);
            }
            return v;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Malformed LUT float at line " + lineNo + ": " + token, ex);
        }
    }
}
