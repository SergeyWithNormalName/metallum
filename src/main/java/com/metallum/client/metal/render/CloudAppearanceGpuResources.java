package com.metallum.client.metal.render;

import com.metallum.client.lighting.EnvironmentDescriptor;
import com.metallum.client.lighting.LightningEnvironmentPolicy;
import com.metallum.client.lighting.cloud.CloudAppearanceShader;
import com.metallum.client.lighting.cloud.CloudShadowFrameState;
import com.metallum.client.lighting.cloud.CloudShadowPolicy;
import com.metallum.client.lighting.cloud.CloudShadowSource;
import com.metallum.client.metal.render.mtl.MTLRenderCommandEncoder;
import com.metallum.client.renderer.temporal.FrameState;
import com.metallum.client.renderer.temporal.FrameStatePacketRing;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.textures.GpuTexture;

import java.nio.ByteBuffer;

/** Per-submit cloud palette and controls. Six face colors are solved once per frame. */
final class CloudAppearanceGpuResources implements AutoCloseable {
    private static final int SUBMERGED_SKY_OFFSET = 9 * 16;
    private static final int STRIDE = SUBMERGED_SKY_OFFSET + 16;
    private static final int IDENTITY_OFFSET = STRIDE * FrameStatePacketRing.SLOT_COUNT;

    private final MetalGpuBuffer buffer;
    private final ByteBuffer storage;
    private final MetalGpuTexture contactDepthFallback;
    private MetalGpuTexture lodFallback;
    private long readySubmit = Long.MIN_VALUE;
    private CloudShadowFrameState solarCloud = CloudShadowFrameState.DISABLED;
    private float solarCloudDensity;

    CloudAppearanceGpuResources(MetalDevice device) {
        this.buffer = new MetalGpuBuffer(device, GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                IDENTITY_OFFSET + STRIDE);
        this.storage = this.buffer.currentStorage();
        // The fragment shader never reads a 1x1 depth source.
        this.contactDepthFallback = (MetalGpuTexture) device.createTexture(
                "Metallum cloud contact fallback", GpuTexture.USAGE_TEXTURE_BINDING,
                GpuFormat.R32_FLOAT, 1, 1, 1, 1);
        for (int index = 0; index < STRIDE; index += Float.BYTES) {
            this.storage.putFloat(IDENTITY_OFFSET + index, 0.0f);
        }
    }

    void prepare(long submit, CloudShadowFrameState cloud, EnvironmentDescriptor environment,
                 int style, float rain, float flash) {
        if (!cloud.enabled()) {
            this.readySubmit = Long.MIN_VALUE;
            return;
        }

        int offset = offset(submit);
        boolean submerged = environment.medium() == EnvironmentDescriptor.Medium.WATER;
        if (style == 0) {
            this.solarCloudDensity = 0.0f;
            this.readySubmit = submerged ? submit : Long.MIN_VALUE;
            if (submerged) {
                this.storage.put(offset, this.storage, IDENTITY_OFFSET, SUBMERGED_SKY_OFFSET);
                put(offset + SUBMERGED_SKY_OFFSET, cloud.skyRed(), cloud.skyGreen(), cloud.skyBlue(), 1.0f);
            }
            return;
        }
        put(offset + SUBMERGED_SKY_OFFSET, cloud.skyRed(), cloud.skyGreen(), cloud.skyBlue(), submerged ? 1.0f : 0.0f);
        float thickness = (style & 255) / 255.0f;
        float softness = ((style >>> 8) & 255) / 255.0f;
        float rim = ((style >>> 16) & 255) / 255.0f;
        float sunY = environment.moon() ? -environment.toLightY() : environment.toLightY();
        float day = smoothstep(-0.025f, 0.41f, sunY);
        float twilight = (1.0f - day) * smoothstep(-0.27f, -0.065f, sunY);
        float night = 1.0f - day - twilight;
        float sign = environment.moon() && sunY >= -0.14f ? -1.0f : 1.0f;
        float lightX = sign * environment.toLightX();
        float lightY = sign * environment.toLightY();
        float lightZ = sign * environment.toLightZ();
        float moon = Math.max(0.08f, environment.moonPhaseBrightness());
        this.solarCloud = cloud;
        this.solarCloudDensity = !environment.moon() && environment.medium() == EnvironmentDescriptor.Medium.AIR
                ? smoothstep(0.10f, 0.53f, thickness) : 0.0f;

        float sunsetHue = 0.36f * cloud.horizonStrength();
        float horizonRed = Math.max(0.06f, cloud.horizonRed());
        float sunsetGreen = mix(0.40f, Math.clamp(cloud.horizonGreen() / horizonRed, 0.14f, 1.0f),
                sunsetHue);
        float sunsetBlue = mix(0.17f, Math.clamp(cloud.horizonBlue() / horizonRed, 0.14f, 1.0f),
                sunsetHue);

        float wet = rain * (2.0f - rain);
        float clear = Math.max(0.0f, 1.0f - wet / CloudAppearanceShader.OVERCAST_CUTOFF);
        float weatherTransmission = clear * clear * (1.0f - 0.70f * environment.thunder());
        float rimEnergy = rim * (1.48f * day + 1.54f * twilight + 0.22f * night * moon) * weatherTransmission;
        float styleBlend = Math.clamp(0.42f + 0.68f * thickness + 0.12f * rim, 0.0f, 1.0f);
        put(offset, lightX, lightY, lightZ, thickness);
        put(offset + 16, softness, wet, mix(styleBlend, 1.0f, wet), 1.0f);
        put(offset + 32, (0.94f * day + twilight + 0.34f * night) * rimEnergy,
                (0.98f * day + sunsetGreen * twilight + 0.57f * night) * rimEnergy,
                (day + sunsetBlue * twilight + night) * rimEnergy, 0.0f);

        float overcastLight = (1.0f - 0.63f * environment.thunder())
                * mix(0.19f, 1.0f, day + 0.65f * twilight);
        // The existing atmospheric flash already includes timing and distance to the strike.
        float stormFlash = smoothstep(0.55f, 0.98f, wet) * flash * 0.072f;
        float skyBlue = Math.max(0.015f, cloud.skyBlue());
        float coolRed = mix(0.40f, Math.clamp(cloud.skyRed() / skyBlue, 0.30f, 1.0f) * 0.78f, 0.25f);
        float coolGreen = mix(0.56f, Math.clamp(cloud.skyGreen() / skyBlue, 0.30f, 1.0f) * 0.78f, 0.25f);
        for (int face = 0; face < 6; face++) {
            float diffuse = Math.max(0.0f, switch (face) {
                case 0 -> -lightY;
                case 1 -> lightY;
                case 2 -> -lightZ;
                case 3 -> lightZ;
                case 4 -> -lightX;
                default -> lightX;
            });
            float top = face == 1 ? 1.0f : 0.0f;
            float lower = face == 0 ? 1.0f : 0.0f;
            float dayLighting = Math.clamp(0.22f - 0.22f * lower + 0.70f * diffuse + 0.18f * top, 0.0f, 1.0f);
            float duskLighting = Math.clamp(0.12f - 0.12f * lower + 0.75f * diffuse + 0.22f * top, 0.0f, 1.0f);
            float moonLighting = (0.12f * top + 0.88f * diffuse) * moon;
            float shade = 0.94f - 0.12f * lower;
            float overcast = overcastLight * (0.64f + 0.15f * top + 0.06f * diffuse - 0.18f * lower);
            float flashLight = stormFlash * (0.62f + 0.22f * lower - 0.14f * top);
            put(offset + (face + 3) * 16,
                    mix(day * mix(coolRed * shade, 1.26f, dayLighting)
                            + twilight * mix(0.109f, 1.36f, duskLighting)
                            + night * (0.010f + 0.033f * moonLighting), 0.110f * overcast, wet)
                            + flashLight * LightningEnvironmentPolicy.LIGHTNING_RED,
                    mix(day * mix(coolGreen * shade, 1.24f, dayLighting)
                            + twilight * mix(0.124f, sunsetGreen * 1.36f, duskLighting)
                            + night * (0.019f + 0.053f * moonLighting), 0.128f * overcast, wet)
                            + flashLight * LightningEnvironmentPolicy.LIGHTNING_GREEN,
                    mix(day * mix(0.78f * shade, 1.19f, dayLighting)
                            + twilight * mix(0.227f, sunsetBlue * 1.36f, duskLighting)
                            + night * (0.043f + 0.094f * moonLighting), 0.155f * overcast, wet)
                            + flashLight * LightningEnvironmentPolicy.LIGHTNING_BLUE,
                    0.0f);
        }
        this.readySubmit = submit;
    }

    void bind(MTLRenderCommandEncoder encoder, long submit, MetalGpuTexture target, boolean steppedMesh) {
        encoder.setBuffer(this.buffer.nativeHandle(),
                submit == this.readySubmit ? offset(submit) : IDENTITY_OFFSET,
                CloudAppearanceShader.SKY_BUFFER_SLOT, MetalCompiledRenderPipeline.STAGE_VERTEX);
        if (steppedMesh) {
            GpuTexture snapshot = !PlanarReflectionRenderer.isRendering() && ScreenSpaceReflectionRenderer.isCaptureValid()
                    ? ScreenSpaceReflectionRenderer.capturedDepthTexture() : null;
            MetalGpuTexture contactDepth = snapshot instanceof MetalGpuTexture depth
                    && !depth.isClosed() && target.getWidth(0) == depth.getWidth(0)
                    && target.getHeight(0) == depth.getHeight(0) ? depth : this.contactDepthFallback;
            encoder.setTexture(contactDepth.nativeHandle(), CloudAppearanceShader.CONTACT_DEPTH_SLOT,
                    MetalCompiledRenderPipeline.STAGE_FRAGMENT);
        }
    }

    void bindLodFallback(MetalDevice device, MTLRenderCommandEncoder encoder) {
        if (this.lodFallback == null) {
            this.lodFallback = (MetalGpuTexture) device.createTexture("Inactive cloud LOD depth",
                    GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.D32_FLOAT, 1, 1, 1, 1);
        }
        encoder.setTexture(this.lodFallback.nativeHandle(), DistantCloudDepth.TEXTURE, MetalCompiledRenderPipeline.STAGE_FRAGMENT);
        encoder.setBuffer(this.buffer.nativeHandle(), IDENTITY_OFFSET, DistantCloudDepth.BUFFER,
                MetalCompiledRenderPipeline.STAGE_FRAGMENT);
    }

    float solarTransmission(long submit, FrameState.CameraPosition camera, CloudShadowSource source) {
        CloudShadowFrameState cloud = this.solarCloud;
        if (submit != this.readySubmit || this.solarCloudDensity <= 0.0f || cloud.toLightY() <= 0.12f) {
            return 1.0f;
        }
        float t = CloudShadowPolicy.rayIntersectionT((float) camera.y(), cloud.toLightY(), cloud.cloudHeight());
        if (t <= 0.0f || t >= 0.81f * cloud.cloudFogEnd()) {
            return 1.0f;
        }
        // The same periodic vanilla mask drives cloud shadows and cloud mesh positions.
        // Evaluate the centre of the solar ray once for the entire celestial effect.
        float cellSize = CloudShadowPolicy.CELL_SIZE_BLOCKS;
        float u = (float) ((camera.x() + cloud.toLightX() * t + cloud.cloudOffsetX()) % cloud.gridWidth()) / cellSize;
        float v = (float) ((camera.z() + cloud.toLightZ() * t + cloud.cloudOffsetZ()) % cloud.gridHeight()) / cellSize;
        float coverage = source.sampleBilinear(u - 0.5f, v - 0.5f);
        float fade = 1.0f - smoothstep(0.47f, 0.81f, t / cloud.cloudFogEnd());
        return 1.0f - 0.36f * this.solarCloudDensity * smoothstep(0.48f, 0.92f, coverage) * fade;
    }

    private static float mix(float from, float to, float blend) {
        return from + (to - from) * blend;
    }

    private static float smoothstep(float from, float to, float value) {
        float blend = Math.clamp((value - from) / (to - from), 0.0f, 1.0f);
        return blend * blend * (3.0f - 2.0f * blend);
    }

    private static int offset(long submit) {
        return (int) (submit % FrameStatePacketRing.SLOT_COUNT) * STRIDE;
    }

    private void put(int offset, float x, float y, float z, float w) {
        this.storage.putFloat(offset, x);
        this.storage.putFloat(offset + 4, y);
        this.storage.putFloat(offset + 8, z);
        this.storage.putFloat(offset + 12, w);
    }

    @Override
    public void close() {
        this.buffer.close();
        this.contactDepthFallback.close();
        if (this.lodFallback != null) this.lodFallback.close();
    }
}
