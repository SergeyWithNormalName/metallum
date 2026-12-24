package com.metallum.client.lighting.cloud;

import com.metallum.client.lighting.EnvironmentDescriptor;
import com.metallum.client.renderer.style.LinearColor;
import net.minecraft.client.CloudStatus;
import net.minecraft.util.ARGB;

import java.util.Objects;

/**
 * Immutable per-frame cloud shadow state extracted directly from Minecraft 26.2 environment.
 */
public record CloudShadowFrameState(
        CloudShadowMode mode,
        float cloudHeight,
        float cloudThickness,
        float cloudOpacity,
        float cloudFogEnd,
        float cloudOffsetX,
        float cloudOffsetZ,
        float gridWidth,
        float gridHeight,
        float toLightX,
        float toLightY,
        float toLightZ,
        float cloudRed,
        float cloudGreen,
        float cloudBlue,
        float skyRed,
        float skyGreen,
        float skyBlue,
        float horizonRed,
        float horizonGreen,
        float horizonBlue,
        float horizonStrength,
        long patternGeneration,
        boolean directShadowEnabled,
        boolean skyReflectionEnabled,
        boolean enabled,
        float starSin,
        float starCos,
        float starRadiance
) {
    // Approximate the energy of the fading sunset fan over a dark sky.
    // Its RGB stays saturated long after the visible band has narrowed.
    public float waterHorizonWeight() {
        return horizonStrength * horizonStrength;
    }

    /** Same lunar transition as the full-detail water shader. */
    public float waterNightWeight(EnvironmentDescriptor environment) {
        if (!skyReflectionEnabled || !environment.moon()) return 0.0f;
        float t = Math.clamp((Math.abs(environment.toLightY()) - 0.03f) / 0.29f, 0.0f, 1.0f);
        return t * t * (3.0f - 2.0f * t) * (1.0f - waterHorizonWeight());
    }

    // The night sky disc can be pure black while sky irradiance is still nonzero.
    // Use a small scattered component for water only. Leave authored skies intact.
    public float waterSkyFloor(EnvironmentDescriptor environment) {
        float peak = Math.max(skyRed, Math.max(skyGreen, skyBlue));
        return 0.085f * waterNightWeight(environment) * Math.max(0.0f, 1.0f - 24.0f * peak);
    }

    public static final CloudShadowFrameState DISABLED = new CloudShadowFrameState(
            CloudShadowMode.NONE,
            0.0f,
            CloudShadowPolicy.CLOUD_THICKNESS_BLOCKS,
            0.0f,
            0.0f,
            0.0f,
            0.0f,
            3072.0f,
            3072.0f,
            0.0f,
            1.0f,
            0.0f,
            0.0f,
            0.0f,
            0.0f,
            0.0f,
            0.0f,
            0.0f,
            0.0f,
            0.0f,
            0.0f,
            0.0f,
            0L,
            false,
            false,
            false,
            0.0f,
            1.0f,
            0.0f
    );

    public CloudShadowFrameState {
        Objects.requireNonNull(mode, "mode");
    }

    public static CloudShadowFrameState disabled() {
        return DISABLED;
    }

    /**
     * Extracts an immutable CloudShadowFrameState from the current frame's Minecraft level and environment state.
     */
    public static CloudShadowFrameState extract(
            final CloudStatus cloudStatus,
            final float cloudHeight,
            final int cloudColorArgb,
            final int skyColorArgb,
            final int horizonColorArgb,
            final int cloudRangeChunks,
            final long gameTime,
            final float partialTick,
            final EnvironmentDescriptor environment,
            final CloudShadowSource source
    ) {
        return extract(cloudStatus, cloudHeight, cloudColorArgb, skyColorArgb, horizonColorArgb,
                cloudRangeChunks, gameTime, partialTick, environment, source,
                0.0f, 0.0f, 0.0f);
    }

    public static CloudShadowFrameState extract(
            final CloudStatus cloudStatus,
            final float cloudHeight,
            final int cloudColorArgb,
            final int skyColorArgb,
            final int horizonColorArgb,
            final int cloudRangeChunks,
            final long gameTime,
            final float partialTick,
            final EnvironmentDescriptor environment,
            final CloudShadowSource source,
            final float starAngle,
            final float starBrightness,
            final float rainBrightness
    ) {
        if (environment == null || environment.profile() != EnvironmentDescriptor.Profile.CELESTIAL) {
            return DISABLED;
        }

        float opacity = ARGB.alpha(cloudColorArgb) / 255.0f;
        boolean sourceAvailable = source != null && source.isAvailable();
        CloudShadowMode mode = CloudShadowMode.fromMinecraft(cloudStatus, cloudHeight, opacity, sourceAvailable);
        boolean cloudsEnabled = mode != CloudShadowMode.NONE;

        LinearColor cloudColor = LinearColor.fromSrgb(
                ARGB.red(cloudColorArgb) / 255.0f,
                ARGB.green(cloudColorArgb) / 255.0f,
                ARGB.blue(cloudColorArgb) / 255.0f
        );
        LinearColor skyColor = LinearColor.fromSrgb(
                ARGB.red(skyColorArgb) / 255.0f,
                ARGB.green(skyColorArgb) / 255.0f,
                ARGB.blue(skyColorArgb) / 255.0f
        );
        LinearColor horizonColor = LinearColor.fromSrgb(
                ARGB.red(horizonColorArgb) / 255.0f,
                ARGB.green(horizonColorArgb) / 255.0f,
                ARGB.blue(horizonColorArgb) / 255.0f
        );

        int width = sourceAvailable ? source.width() : 256;
        float gridW = sourceAvailable ? source.gridWidthBlocks() : 3072.0f;
        float gridH = sourceAvailable ? source.gridHeightBlocks() : 3072.0f;

        float offsetX = CloudShadowPolicy.computeCloudOffsetX(gameTime, partialTick, width);
        float offsetZ = CloudShadowPolicy.computeCloudOffsetZ();
        boolean starsVisible = Float.isFinite(starAngle) && Float.isFinite(starBrightness)
                && starBrightness > 0.0f && Float.isFinite(rainBrightness) && rainBrightness > 0.0f;
        float starSin = starsVisible ? (float) Math.sin(starAngle) : 0.0f;
        float starCos = starsVisible ? (float) Math.cos(starAngle) : 1.0f;
        float starBrightnessClamped = starsVisible ? Math.min(1.0f, starBrightness) : 0.0f;
        // Vanilla sends brightness in both RGB and the star quad's additive alpha.
        float starRadiance = LinearColor.srgbToLinearChannel(starBrightnessClamped)
                * starBrightnessClamped * Math.clamp(rainBrightness, 0.0f, 1.0f);
        // At twilight the reflected signal falls below the visible sky gradient.
        // Fade it here so water fragments can skip the atlas until stars are legible.
        float starFade = Math.clamp((starRadiance - 0.005f) / 0.013f, 0.0f, 1.0f);
        starRadiance *= starFade * starFade * (3.0f - 2.0f * starFade);

        return new CloudShadowFrameState(
                mode,
                Float.isFinite(cloudHeight) ? cloudHeight : 0.0f,
                CloudShadowPolicy.CLOUD_THICKNESS_BLOCKS,
                cloudsEnabled ? opacity : 0.0f,
                Math.max(cloudRangeChunks * 16.0f, 16.0f),
                offsetX,
                offsetZ,
                gridW,
                gridH,
                environment.toLightX(),
                environment.toLightY(),
                environment.toLightZ(),
                cloudColor.red(),
                cloudColor.green(),
                cloudColor.blue(),
                skyColor.red(),
                skyColor.green(),
                skyColor.blue(),
                horizonColor.red(),
                horizonColor.green(),
                horizonColor.blue(),
                ARGB.alpha(horizonColorArgb) / 255.0f,
                sourceAvailable ? source.generation() : 0L,
                cloudsEnabled && environment.sunShadowEligible(),
                true,
                cloudsEnabled,
                starSin,
                starCos,
                starsVisible ? starRadiance : 0.0f
        );
    }
}
