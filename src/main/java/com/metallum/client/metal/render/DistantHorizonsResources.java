package com.metallum.client.metal.render;

import com.metallum.Metallum;
import com.metallum.client.lighting.EnvironmentDescriptor;
import com.metallum.client.lighting.SunShadowFrame;
import com.metallum.client.lighting.cloud.CloudShadowFrameState;
import com.metallum.client.lighting.cloud.CloudShadowMode;
import com.metallum.client.lighting.cloud.CloudShadowPolicy;
import com.metallum.client.lighting.reflection.WaterReflectionConfig;
import com.metallum.client.metal.render.mtl.MTLRenderCommandEncoder;
import com.metallum.client.renderer.style.AtmosphereStylePolicy;
import com.metallum.client.renderer.style.LinearColor;
import com.metallum.client.renderer.style.VisualStyleRuntime;
import com.metallum.client.renderer.style.WaterStyleProfile;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.fog.FogData;

import java.nio.ByteBuffer;
import java.nio.ShortBuffer;

/** One immutable packet per submit. DH uses the same camera-relative origin as the shadow caster. */
final class DistantHorizonsResources implements AutoCloseable {
    // 6 lit and 6 shadowed faces, 4 matrix columns, controls, sky, horizon, sun ray and height window.
    static final int MATRIX = 12 * 16;
    static final int CONTROL = MATRIX + 64;
    static final int SKY = CONTROL + 16;
    static final int HORIZON = SKY + 16;
    static final int RAY = HORIZON + 16;
    static final int ORIGIN = RAY + 16;
    static final int WATER_DARKNESS = ORIGIN + 8;
    static final int WATER_BODY = ORIGIN + 12;
    // Camera X/Z relative to the height window, absolute camera Y, SSR strength.
    static final int WATER = ORIGIN + 16;
    static final int MIST = WATER + 32;
    // Vertex rows 25..29. Projection, periodic grid, direction slope and open-sky fill.
    static final int CLOUD = MIST + 32;
    static final int CLOUD_FILL = CLOUD + 48;
    static final int WATER_GRID = 30 * 16;
    static final int STRIDE = 512;
    private static final int IDENTITY = STRIDE * MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT;
    private static final int HEIGHT_START = IDENTITY + STRIDE;
    private static final int HEIGHT_BYTES = 2 * DistantTerrainHeights.WINDOW_SHORTS;
    private final DistantTerrainHeights.Window[] windows =
            new DistantTerrainHeights.Window[MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT];
    private final ShortBuffer heights;
    private final MetalGpuBuffer buffer;
    private final ByteBuffer storage;
    private final MetalGpuTexture fallback;
    private boolean reportedShadow, reportedSky, reportedHeights, reportedClouds;
    private long prepared = Long.MIN_VALUE;
    private MetalGpuTexture shadow;

    DistantHorizonsResources(MetalDevice device, MetalGpuTexture fallback) {
        this.fallback = fallback;
        this.shadow = fallback;
        this.buffer = new MetalGpuBuffer(device,
                MetalGpuBuffer.USAGE_UNIFORM | MetalGpuBuffer.USAGE_COPY_DST, HEIGHT_START + HEIGHT_BYTES * windows.length);
        this.storage = buffer.currentStorage();
        this.heights = storage.slice(HEIGHT_START, HEIGHT_BYTES * windows.length).order(storage.order()).asShortBuffer();
        for (int i = 0; i < windows.length; i++) windows[i] = new DistantTerrainHeights.Window();
        for (int i = IDENTITY; i < IDENTITY + STRIDE; i += 4) storage.putFloat(i, 0);
    }

    static void writeMist(ByteBuffer packet, int offset, FogData fog) {
        int base = offset + MIST;
        if (fog instanceof AtmosphereStylePolicy.MistState state && state.metallum$hasMist()
                && fog.environmentalEnd > fog.environmentalStart) {
            packet.putFloat(base, LinearColor.srgbToLinearChannel(fog.color.x));
            packet.putFloat(base + 4, LinearColor.srgbToLinearChannel(fog.color.y));
            packet.putFloat(base + 8, LinearColor.srgbToLinearChannel(fog.color.z));
            packet.putFloat(base + 12, 1.0f / (fog.environmentalEnd - fog.environmentalStart));
            packet.putFloat(base + 16, fog.environmentalStart);
        } else {
            packet.putFloat(base + 12, 0.0f);
        }
    }

    static final float END_LIGHT_MODE = -1.0f;

    void bind(MTLRenderCommandEncoder encoder, long submit, EnvironmentDescriptor light,
              CloudShadowFrameState sky, boolean active, SunShadowGpuResources resources) {
        int offset = IDENTITY;
        boolean end = light != null && light.profile() == EnvironmentDescriptor.Profile.END;
        var clouds = end ? null : fallback.device().cloudShadowResources();
        MetalGpuTexture transmittance = clouds == null ? null : clouds.transmittanceTexture();
        boolean cloudMapReady = transmittance != null && !transmittance.isClosed();
        if (active) {
            offset = (int) (submit % MetalCommandEncoder.MAX_SUBMITS_IN_FLIGHT) * STRIDE;
            if (prepared != submit) {
                if (end) {
                    writeEndLighting(storage, offset, light);
                    shadow = fallback;
                    prepared = submit;
                } else {
                    SunShadowFrame frame = resources != null && resources.isReady(submit)
                            ? resources.frameForSubmit(submit) : null;
                    boolean mapped = frame != null && frame.needsShadowPass();
                    var fog = Minecraft.getInstance().gameRenderer.gameRenderState().levelRenderState.cameraRenderState.fogData;
                    writeMist(storage, offset, fog);
                    // Spare zw lanes of the water height-window origin. Keep the packet size unchanged.
                    DistantWaterComposite.writeJitter(storage, offset + WATER + 24, submit);
                    writeLighting(storage, offset, light, mapped ? frame : null);
                    writeClouds(storage, offset, cloudMapReady ? sky : CloudShadowFrameState.DISABLED);
                    if (!reportedClouds && storage.getFloat(offset + CLOUD + 12) > 0) {
                        reportedClouds = true;
                        Metallum.LOGGER.info("DH cloud shadows active, shared terrain transmittance");
                    }
                    var water = VisualStyleRuntime.activeWater();
                    storage.putFloat(offset + WATER_GRID + 4, waterExtinction(water));
                    storage.putFloat(offset + WATER_GRID + 8, water.transmission());
                    boolean traceLodWater = water.enhanced() && WaterReflectionConfig.isScreenSpaceActive();
                    prepareHeights(offset, light, mapped, traceLodWater ? water.reflectionStrength() : 0);
                    float strength = water.enhanced() && sky.skyReflectionEnabled()
                            ? water.reflectionStrength() * water.skyReflectionStrength() : 0;
                    // Match terrainWaterReflection for a flat unresolved wave normal.
                    storage.putFloat(offset + WATER_BODY, water.reflectionBodyStrength());
                    writeSky(storage, offset, light, sky, strength, water.enhanced(),
                            1.0f - 0.48f * water.roughness());
                    shadow = mapped ? resources.cascadeDepth(frame.cascadeCount() - 1) : fallback;
                    if (mapped && !reportedShadow) {
                        reportedShadow = true;
                        Metallum.LOGGER.info("DH sun receiver active, last cascade ends at {} blocks",
                                frame.cascadeSplit(frame.cascadeCount() - 1));
                    }
                    if (strength > 0 && !reportedSky) {
                        reportedSky = true;
                        Metallum.LOGGER.info("DH water sky reflection active");
                    }
                    prepared = submit;
                }
            }
        }
        encoder.setBuffer(buffer.nativeHandle(), offset, DistantHorizonsLighting.SLOT, MetalCompiledRenderPipeline.STAGE_VERTEX);
        encoder.setBuffer(buffer.nativeHandle(), HEIGHT_START + (active && !end ? offset / STRIDE * HEIGHT_BYTES : 0),
                DistantHorizonsLighting.HEIGHT_SLOT, MetalCompiledRenderPipeline.STAGE_VERTEX);
        encoder.setTexture((active && !end ? shadow : fallback).nativeHandle(), DistantHorizonsLighting.SHADOW_SLOT,
                MetalCompiledRenderPipeline.STAGE_VERTEX);
        encoder.setTexture((cloudMapReady ? transmittance : fallback.device().inactiveColorSample()).nativeHandle(),
                DistantHorizonsLighting.CLOUD_SLOT, MetalCompiledRenderPipeline.STAGE_VERTEX);
    }

    static void writeEndLighting(ByteBuffer out, int offset, EnvironmentDescriptor light) {
        // Clear any stale Overworld sky, cloud, shadow or water state from this ring slot.
        for (int i = offset; i < offset + STRIDE; i += 4) out.putFloat(i, 0.0f);
        float r = light.ambientRed() / (float) Math.PI;
        float g = light.ambientGreen() / (float) Math.PI;
        float b = light.ambientBlue() / (float) Math.PI;
        for (int face = 0; face < 6; face++) {
            int row = offset + face * 16;
            out.putFloat(row, r);
            out.putFloat(row + 4, g);
            out.putFloat(row + 8, b);
            out.putFloat(row + 12, END_LIGHT_MODE);
        }
    }

    void bindWater(MTLRenderCommandEncoder encoder, long submit, boolean active) {
        int slot = (int) (submit % windows.length);
        int offset = active && submit == prepared ? slot * STRIDE : IDENTITY;
        encoder.setBuffer(buffer.nativeHandle(), offset + WATER, DistantHorizonsLighting.SLOT,
                MetalCompiledRenderPipeline.STAGE_FRAGMENT);
        encoder.setBuffer(buffer.nativeHandle(), HEIGHT_START + slot * HEIGHT_BYTES,
                DistantHorizonsLighting.HEIGHT_SLOT, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
    }

    // DH has one opacity channel. Collapse the near shader's RGB absorption
    // to luminance and use its path-length scale and turbidity.
    static float waterExtinction(WaterStyleProfile water) {
        if (water.shoreOpticsWeight() == 0) return 0;
        var a = water.absorption();
        float absorption = 0.2126f * Math.max(a.red(), 0.04f) + 0.7152f * Math.max(a.green(), 0.015f)
                + 0.0722f * Math.max(a.blue(), 0.006f);
        float scatter = water.waterInscatterWeight();
        return (absorption * Math.max(water.opticalDepth(), 0.70f) + 0.065f * scatter) * (1.40f - 0.50f * scatter);
    }

    private void prepareHeights(int offset, EnvironmentDescriptor light, boolean mapped, float strength) {
        int ray = offset + RAY;
        storage.putFloat(ray + 12, 0);
        storage.putFloat(offset + WATER + 12, 0);
        float length = (float) Math.hypot(light.toLightX(), light.toLightZ());
        boolean shadows = mapped && !light.moon() && light.toLightY() > 0 && length >= 0.08f;
        storage.putFloat(offset + WATER_GRID, 0);
        Minecraft mc = Minecraft.getInstance();
        var world = DistantTerrainHeights.world(mc.level);
        if (world == null || mc.player == null) return;
        int x = (mc.player.getBlockX() >> 6) - 8;
        int z = (mc.player.getBlockZ() >> 6) - 8;
        int slot = offset / STRIDE;
        windows[slot].update(world, x, z, heights, slot * DistantTerrainHeights.WINDOW_SHORTS);
        if (strength > 0 && mc.level != null) {
            var camera = mc.gameRenderer.mainCamera().position();
            storage.putFloat(offset + WATER, (float) (camera.x - x * 64));
            storage.putFloat(offset + WATER + 4, (float) (camera.z - z * 64));
            storage.putFloat(offset + WATER + 8, (float) camera.y);
            storage.putFloat(offset + WATER + 12, strength);
            storage.putFloat(offset + WATER + 16, x * 64);
            storage.putFloat(offset + WATER + 20, z * 64);
        }
        storage.putFloat(offset + WATER_GRID, DistantTerrainHeights.SAMPLES);
        storage.putFloat(offset + ORIGIN, x * 64);
        storage.putFloat(offset + ORIGIN + 4, z * 64);
        if (!shadows) return;
        if (!reportedHeights) {
            reportedHeights = true;
            Metallum.LOGGER.info("DH directional terrain shadows active");
        }
        storage.putFloat(ray, light.toLightX() / length);
        storage.putFloat(ray + 4, light.toLightZ() / length);
        storage.putFloat(ray + 8, light.toLightY() / length);
        storage.putFloat(ray + 12, Math.min(1, (length - 0.08f) * 6));
    }

    // An unresolved wave field reflects a broad sky lobe. Never request a second
    // reflection capture or read the current framebuffer for the distant mesh.
    static void writeSky(ByteBuffer out, int offset, EnvironmentDescriptor light,
                         CloudShadowFrameState sky, float strength, boolean enhanced, float surfaceResponse) {
        int row = offset + SKY;
        float night = sky.waterNightWeight(light);
        out.putFloat(offset + WATER_DARKNESS, strength * night);
        float twilight = sky.waterHorizonWeight();
        if (strength == 0 && (!enhanced || twilight == 0)) {
            // This ring slot may still contain the previous sunset.
            out.putLong(row, 0).putLong(row + 8, 0);
            out.putLong(offset + HORIZON, 0).putLong(offset + HORIZON + 8, 0);
            return;
        }
        float gain = 1.0f - 0.72f * night;
        var waterSky = WaterSkyRadiance.resolve(sky, light);
        out.putFloat(row, waterSky.red() * gain);
        out.putFloat(row + 4, waterSky.green() * gain);
        out.putFloat(row + 8, waterSky.blue() * gain);
        out.putFloat(row + 12, strength * surfaceResponse);

        // The sign follows the sun even after the moon takes over direct lighting.
        // Twilight haze is independent of the optional sky reflection.
        float direction = Math.signum(light.toLightX()) * (light.moon() ? -1.0f : 1.0f);
        float haze = enhanced ? twilight * (1 - light.rain()) * (1 - light.thunder()) : 0;
        row = offset + HORIZON;
        out.putFloat(row, linearSky(sky.horizonRed(), gain));
        out.putFloat(row + 4, linearSky(sky.horizonGreen(), gain));
        out.putFloat(row + 8, linearSky(sky.horizonBlue(), gain));
        out.putFloat(row + 12, direction * haze);
    }

    private static float linearSky(float channel, float gain) {
        return Math.max(channel * gain, 0.0f);
    }

    static void writeClouds(ByteBuffer out, int offset, CloudShadowFrameState sky) {
        int base = offset + CLOUD;
        float weight = sky.directShadowEnabled() && sky.enabled() && sky.cloudOpacity() > 0.005f
                ? CloudShadowPolicy.horizonStabilityWeight(sky.toLightY()) : 0;
        out.putFloat(base + 12, weight);
        if (weight == 0) return;
        float middle = sky.mode() == CloudShadowMode.VOLUMETRIC ? sky.cloudThickness() * 0.5f : 0;
        out.putFloat(base, sky.cloudHeight());
        out.putFloat(base + 4, sky.cloudHeight() + sky.cloudThickness());
        out.putFloat(base + 8, sky.cloudHeight() + middle);
        out.putFloat(base + 16, sky.cloudOffsetX());
        out.putFloat(base + 20, sky.cloudOffsetZ());
        out.putFloat(base + 24, 1 / Math.max(1, sky.gridWidth()));
        out.putFloat(base + 28, 1 / Math.max(1, sky.gridHeight()));
        out.putFloat(base + 32, sky.toLightX() / sky.toLightY());
        out.putFloat(base + 36, sky.toLightZ() / sky.toLightY());
    }

    static void writeLighting(ByteBuffer out, int offset, EnvironmentDescriptor light, SunShadowFrame frame) {
        // EDhDirection is down, up, north, south, west, east.
        face(out, offset, 0, light, -light.toLightY());
        face(out, offset, 1, light, light.toLightY());
        face(out, offset, 2, light, -light.toLightZ());
        face(out, offset, 3, light, light.toLightZ());
        face(out, offset, 4, light, -light.toLightX());
        face(out, offset, 5, light, light.toLightX());
        int control = offset + CONTROL;
        if (frame == null) {
            out.putLong(control, 0);
            out.putLong(control + 8, 0);
            return;
        }
        int last = frame.cascadeCount() - 1;
        float end = frame.cascadeSplit(last);
        float start = end - (end - frame.cascadeSplit(last - 1)) * frame.budget().farFadeFraction();
        frame.writeShadowFromWorldRelative(last, out, offset + MATRIX);
        out.putFloat(control, end);
        out.putFloat(control + 4, start);
        out.putFloat(control + 8, frame.budget().receiverDepthBias());
        out.putFloat(control + 12, frame.cascadeReceiverNormalBias(last));
    }

    private static void face(ByteBuffer out, int offset, int face, EnvironmentDescriptor env, float cosine) {
        float hemisphere = face == 1 ? 1.0f : 0.30f;
        // A cloud attenuates sunlight, while sky and ambient light are still available.
        if (face < 2) {
            int fill = offset + CLOUD_FILL + face * 16;
            out.putFloat(fill, encode(env.ambientRed() + hemisphere * env.skyRed()));
            out.putFloat(fill + 4, encode(env.ambientGreen() + hemisphere * env.skyGreen()));
            out.putFloat(fill + 8, encode(env.ambientBlue() + hemisphere * env.skyBlue()));
        }
        int row = offset + face * 16;
        for (int i = 0; i < 2; ++i, row += 96) {
            float direct = i == 0 ? Math.max(0, cosine) : 0;
            float sky = i == 0 ? hemisphere : 0.42f * hemisphere;
            out.putFloat(row, encode(env.ambientRed() + sky * env.skyRed() + direct * env.directionalRed()));
            out.putFloat(row + 4, encode(env.ambientGreen() + sky * env.skyGreen() + direct * env.directionalGreen()));
            out.putFloat(row + 8, encode(env.ambientBlue() + sky * env.skyBlue() + direct * env.directionalBlue()));
            out.putFloat(row + 12, i == 0 ? 1 : Math.max(0, cosine));
        }
    }

    private static float encode(float irradiance) {
        return LinearColor.linearToSrgbChannel(Math.min(irradiance / (float) Math.PI, 1.0f));
    }

    @Override
    public void close() {
        buffer.close();
        fallback.close();
    }
}
