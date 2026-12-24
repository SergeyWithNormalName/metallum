package com.metallum.client.renderer.style;

import com.metallum.client.gui.style.PreviewCondition;
import net.minecraft.client.Minecraft;

/**
 * Strictly client-side, transient visual time-of-day and weather override active only while
 * the Style Editor is open in live World preview mode. Never mutates saved world clocks or server state.
 */
public final class StyleWorldPreviewOverride {
    public static final long TICKS_PER_DAY = 24_000L;
    public static final long TIME_DAY_TICKS = 4_000L;
    public static final long TIME_SUNSET_TICKS = 12_200L;
    public static final long TIME_NIGHT_TICKS = 18_000L;

    public enum TimeMode {
        NONE(-1L),
        DAY(TIME_DAY_TICKS),
        SUNSET(TIME_SUNSET_TICKS),
        NIGHT(TIME_NIGHT_TICKS);

        private final long dayTick;

        TimeMode(final long dayTick) {
            this.dayTick = dayTick;
        }

        public long dayTick() {
            return dayTick;
        }
    }

    public enum WeatherMode {
        NONE(0.0f, 0.0f),
        CLEAR(0.0f, 0.0f),
        RAIN(1.0f, 0.0f),
        THUNDER(1.0f, 1.0f);

        private final float rainLevel;
        private final float thunderLevel;

        WeatherMode(final float rainLevel, final float thunderLevel) {
            this.rainLevel = rainLevel;
            this.thunderLevel = thunderLevel;
        }

        public float rainLevel() {
            return rainLevel;
        }

        public float thunderLevel() {
            return thunderLevel;
        }
    }

    private static volatile TimeMode timeMode = TimeMode.NONE;
    private static volatile WeatherMode weatherMode = WeatherMode.NONE;

    private StyleWorldPreviewOverride() {
    }

    public static void applyCondition(final PreviewCondition condition, final boolean worldPreviewActive) {
        TimeMode nextTime = TimeMode.NONE;
        WeatherMode nextWeather = WeatherMode.NONE;
        if (worldPreviewActive && condition != null) {
            switch (condition) {
                case DAY -> nextTime = TimeMode.DAY;
                case SUNSET -> nextTime = TimeMode.SUNSET;
                case NIGHT -> nextTime = TimeMode.NIGHT;
                case CLEAR -> nextWeather = WeatherMode.CLEAR;
                case RAIN -> nextWeather = WeatherMode.RAIN;
                case THUNDER -> nextWeather = WeatherMode.THUNDER;
                default -> { }
            }
        }
        setModes(nextTime, nextWeather, true);
    }

    public static void setModesForTest(final TimeMode time, final WeatherMode weather) {
        setModes(time != null ? time : TimeMode.NONE, weather != null ? weather : WeatherMode.NONE, false);
    }

    public static void clear() {
        setModes(TimeMode.NONE, WeatherMode.NONE, true);
    }

    public static void clearForTest() {
        setModes(TimeMode.NONE, WeatherMode.NONE, false);
    }

    private static void setModes(final TimeMode nextTime, final WeatherMode nextWeather, final boolean invalidateClient) {
        boolean changed = timeMode != nextTime || weatherMode != nextWeather;
        timeMode = nextTime;
        weatherMode = nextWeather;
        if (changed && invalidateClient) {
            invalidateClientEnvironmentCaches();
        }
    }

    public static TimeMode activeTimeMode() {
        return timeMode;
    }

    public static WeatherMode activeWeatherMode() {
        return weatherMode;
    }

    public static boolean hasTimeOverride() {
        return timeMode != TimeMode.NONE;
    }

    public static boolean hasWeatherOverride() {
        return weatherMode != WeatherMode.NONE;
    }

    public static boolean isAnyActive() {
        return timeMode != TimeMode.NONE || weatherMode != WeatherMode.NONE;
    }

    public static long applyTimeTickOverride(final long realTotalTicks) {
        TimeMode mode = timeMode;
        if (mode == TimeMode.NONE) {
            return realTotalTicks;
        }
        long dayIndex = Math.max(0L, Math.floorDiv(realTotalTicks, TICKS_PER_DAY));
        return dayIndex * TICKS_PER_DAY + mode.dayTick();
    }

    public static float overrideRainLevel(final float actual) {
        WeatherMode mode = weatherMode;
        return mode == WeatherMode.NONE ? actual : mode.rainLevel();
    }

    public static float overrideThunderLevel(final float actual) {
        WeatherMode mode = weatherMode;
        return mode == WeatherMode.NONE ? actual : mode.thunderLevel();
    }

    private static void invalidateClientEnvironmentCaches() {
        try {
            Minecraft mc = Minecraft.getInstance();
            if (mc == null) {
                return;
            }
            if (mc.level != null) {
                mc.level.environmentAttributes().invalidateTickCache();
            }
            if (mc.gameRenderer != null && mc.gameRenderer.mainCamera() != null) {
                mc.gameRenderer.mainCamera().attributeProbe().reset();
            }
        } catch (Throwable ignored) {
            // Headless tests without live Minecraft client
        }
    }
}
