package com.metallum.client.renderer.style;

import java.util.Locale;
import java.util.Optional;

/**
 * Data-driven display tonemapping operators evaluated in {@code MetallumPresent.metal}.
 * {@link #VANILLA} preserves the pre-Stage-3A headroom curve identically for full backward compatibility.
 */
public enum TonemapOperator {
    VANILLA(0, "vanilla", "metallum.presets.tonemap.vanilla"),
    FILMIC(1, "filmic", "metallum.presets.tonemap.filmic"),
    PBR_NEUTRAL(2, "pbr_neutral", "metallum.presets.tonemap.pbr_neutral"),
    ACES(3, "aces", "metallum.presets.tonemap.aces"),
    AGX(4, "agx", "metallum.presets.tonemap.agx");

    private final int nativeId;
    private final String serializedName;
    private final String translationKey;

    TonemapOperator(final int nativeId, final String serializedName, final String translationKey) {
        this.nativeId = nativeId;
        this.serializedName = serializedName;
        this.translationKey = translationKey;
    }

    public int nativeId() {
        return nativeId;
    }

    public String serializedName() {
        return serializedName;
    }

    public String translationKey() {
        return translationKey;
    }

    public static Optional<TonemapOperator> tryParse(final String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String norm = raw.strip().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        for (TonemapOperator op : values()) {
            if (op.serializedName.equals(norm) || op.name().equalsIgnoreCase(norm)) {
                return Optional.of(op);
            }
        }
        if ("khronos_pbr_neutral".equals(norm) || "pbrneutral".equals(norm)) {
            return Optional.of(PBR_NEUTRAL);
        }
        return Optional.empty();
    }

    public static TonemapOperator parseOrDefault(final String raw, final TonemapOperator fallback) {
        return tryParse(raw).orElse(fallback);
    }
}
