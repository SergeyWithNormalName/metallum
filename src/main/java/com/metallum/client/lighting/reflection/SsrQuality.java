package com.metallum.client.lighting.reflection;

import com.metallum.client.renderer.LightingPreset;

/** Receiver sampling density. The depth hierarchy always uses the full render resolution. */
public enum SsrQuality {
    LOW(450, 8, 11),
    MEDIUM(540, 9, 12),
    HIGH(576, 10, 14),
    ULTRA(648, 12, 16);

    private final int floorHeight;
    private final int minSixteenths;
    private final int maxSixteenths;

    SsrQuality(int floorHeight, int minSixteenths, int maxSixteenths) {
        this.floorHeight = floorHeight;
        this.minSixteenths = minSixteenths;
        this.maxSixteenths = maxSixteenths;
    }

    public int receiverHeight(int width, int height) {
        // Bound the floor on wide displays, preserving the aspect ratio.
        int floor = Math.min(floorHeight, 1280 * height / width);
        return Math.clamp(floor, (height * minSixteenths + 15) / 16, (height * maxSixteenths + 15) / 16);
    }

    public static SsrQuality forPreset(LightingPreset preset) {
        return switch (preset) {
            case PERFORMANCE -> LOW;
            case BALANCED -> MEDIUM;
            case HIGH -> HIGH;
            case ULTRA -> ULTRA;
        };
    }

    static SsrQuality parse(String value, LightingPreset preset) {
        if (value != null) {
            for (SsrQuality quality : values()) if (quality.name().equalsIgnoreCase(value)) return quality;
        }
        return forPreset(preset);
    }
}
