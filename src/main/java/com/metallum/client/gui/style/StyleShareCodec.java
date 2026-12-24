package com.metallum.client.gui.style;

import com.metallum.client.renderer.style.VisualStyleDefinition;
import com.metallum.client.renderer.style.VisualStyleJsonCodec;
import com.metallum.client.renderer.style.VisualStyleRegistry;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Objects;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Compact one-line clipboard preset codec ({@code MACLUMA1:<base64url(gzip(utf8Json))>})
 * with backward-compatible raw JSON auto-detection and strict zip-bomb size limits.
 */
public final class StyleShareCodec {
    public static final String PREFIX = "MACLUMA1:";
    public static final int MAX_DECOMPRESSED_BYTES = 64 * 1024;
    public static final int MAX_ENCODED_CHARS = 96 * 1024;

    private StyleShareCodec() {
    }

    public static String encode(
            final VisualStyleDefinition definition,
            final VisualStyleDefinition parent
    ) {
        Objects.requireNonNull(definition, "definition");
        String compactJson = VisualStyleJsonCodec.toCompactJson(definition,
                VisualStyleRegistry.global().copyBase(definition, parent));
        byte[] utf8 = compactJson.getBytes(StandardCharsets.UTF_8);
        if (utf8.length > MAX_DECOMPRESSED_BYTES) {
            throw new IllegalArgumentException("Preset JSON exceeds 64 KB limit");
        }
        ByteArrayOutputStream compressed = new ByteArrayOutputStream(Math.max(128, utf8.length / 2));
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
            gzip.write(utf8);
        } catch (IOException io) {
            throw new IllegalStateException("Unexpected GZIP encoding failure", io);
        }
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(compressed.toByteArray());
        return PREFIX + encoded;
    }

    public static String decodeToJson(final String rawInput) {
        if (rawInput == null || rawInput.isBlank()) {
            throw new IllegalArgumentException("Clipboard is empty");
        }
        String trimmed = rawInput.strip();
        if (trimmed.length() > MAX_ENCODED_CHARS) {
            throw new IllegalArgumentException("Share string exceeds size limit");
        }
        if (trimmed.startsWith("{")) {
            if (trimmed.getBytes(StandardCharsets.UTF_8).length > MAX_DECOMPRESSED_BYTES) {
                throw new IllegalArgumentException("Preset JSON exceeds 64 KB limit");
            }
            return trimmed;
        }
        if (!trimmed.startsWith(PREFIX)) {
            throw new IllegalArgumentException("Expected MACLUMA1: code or JSON object");
        }
        String payload = stripWhitespace(trimmed.substring(PREFIX.length()));
        if (payload.isEmpty()) {
            throw new IllegalArgumentException("Empty MACLUMA1 payload");
        }
        byte[] compressed;
        try {
            compressed = Base64.getUrlDecoder().decode(payload);
        } catch (IllegalArgumentException badBase64) {
            throw new IllegalArgumentException("Corrupted Base64URL data", badBase64);
        }
        byte[] decompressed = gunzipBounded(compressed);
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(decompressed))
                    .toString();
        } catch (CharacterCodingException badUtf8) {
            throw new IllegalArgumentException("Invalid UTF-8 inside share payload", badUtf8);
        }
    }

    private static byte[] gunzipBounded(final byte[] compressed) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.min(4096, Math.max(256, compressed.length * 2)));
        byte[] scratch = new byte[2048];
        int total = 0;
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
            int read;
            while ((read = gzip.read(scratch)) >= 0) {
                total += read;
                if (total > MAX_DECOMPRESSED_BYTES) {
                    throw new IllegalArgumentException("Decompressed preset exceeds 64 KB limit");
                }
                out.write(scratch, 0, read);
            }
        } catch (IOException badGzip) {
            throw new IllegalArgumentException("Corrupted gzip payload", badGzip);
        }
        if (total == 0) {
            throw new IllegalArgumentException("Share payload decompressed to empty data");
        }
        return out.toByteArray();
    }

    private static String stripWhitespace(final String input) {
        StringBuilder sb = new StringBuilder(input.length());
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (!Character.isWhitespace(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }
}
