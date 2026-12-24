package com.metallum.client.lighting.shader;

import com.metallum.client.renderer.SunShadowLayout;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Objects;

/** Fixed externally-bound fragment ABI for L4 environment and three separate CSM textures. */
public final class EnvironmentShadowBindingAbi {
    public static final int EXPLICIT_REFLECTION_FLAG = 4;
    /** Scene and translucent continuation attachments are floating point and preserve signed RGB. */
    public static final int SIGNED_SCENE_COLOR_FLAG = 8;
    public static final int SURFACE_REFLECTIONS_FLAG = 1 << 12;
    public static final int VERSION = SunShadowLayout.ABI_VERSION;
    public static final int PARAMS_SLOT = 26;
    public static final int SHADOW_TEXTURE_0_SLOT = 13;
    public static final int SHADOW_TEXTURE_1_SLOT = 14;
    public static final int SHADOW_TEXTURE_2_SLOT = 15;
    public static final int PARAMS_BYTES = SunShadowLayout.PARAMS_BYTES;

    public static final int MATRIX_0_OFFSET = 0;
    public static final int MATRIX_1_OFFSET = 64;
    public static final int MATRIX_2_OFFSET = 128;
    public static final int DIRECTION_AND_FLAGS_OFFSET = 192;
    public static final int DIRECTIONAL_RADIANCE_OFFSET = 208;
    public static final int SKY_IRRADIANCE_OFFSET = 224;
    public static final int AMBIENT_RADIANCE_OFFSET = 240;
    public static final int CASCADE_SPLITS_OFFSET = 256;
    public static final int TEXEL_AND_BIAS_OFFSET = 272;
    public static final int CASCADE_BLEND_OFFSET = 288;
    /** xyz hold the cascade transition fractions; the spare lane carries the underwater weight. */
    public static final int CASCADE_BLEND_UNDERWATER_WEIGHT_OFFSET = CASCADE_BLEND_OFFSET + 12;
    public static final int CONTRACT_OFFSET = 304;
    public static final int WORLD_UP_AND_MEDIUM_OFFSET = 320;
    public static final int CASCADE_NORMAL_BIAS_OFFSET = 336;
    /** Reserved L4 tail promoted to the versioned, allocation-free L8 material environment. */
    public static final int MATERIAL_WEATHER_AND_TIME_OFFSET = 352;
    public static final int MATERIAL_CONTRACT_OFFSET = 368;
    /** Version 2 assigns live data-driven style optics, GI and Thin SSS uniforms at offset 512+. */
    public static final int MATERIAL_CONTRACT_VERSION = 2;

    /** Writes the interior overlaps and the last cascade's fade to unshadowed light. */
    public static void writeCascadeBlend(
            final ByteBuffer packet,
            final SunShadowLayout.Budget budget,
            final float underwaterWeight
    ) {
        Objects.requireNonNull(packet, "packet");
        if (packet.limit() < CONTRACT_OFFSET) {
            throw new IllegalArgumentException("Environment packet is too small for cascadeBlend");
        }
        float weight = Float.isFinite(underwaterWeight)
                ? Math.clamp(underwaterWeight, 0.0f, 1.0f)
                : 0.0f;
        packet.putFloat(CASCADE_BLEND_OFFSET, budget.transitionFraction(0));
        packet.putFloat(CASCADE_BLEND_OFFSET + Float.BYTES, budget.transitionFraction(1));
        packet.putFloat(CASCADE_BLEND_OFFSET + 2 * Float.BYTES, budget.transitionFraction(2));
        packet.putFloat(CASCADE_BLEND_UNDERWATER_WEIGHT_OFFSET, weight);
    }

    /** CLOUD-1: Vanilla-synchronized cloud shadow parameters appended to environment packet. */
    public static final int CLOUD_OFFSET_AND_GRID_SIZE_OFFSET = CloudShadowBindingAbi.CLOUD_OFFSET_AND_GRID_SIZE_OFFSET; // 384
    public static final int CLOUD_PARAMS_OFFSET = CloudShadowBindingAbi.CLOUD_PARAMS_OFFSET;                             // 400
    public static final int CLOUD_COLOR_AND_REFLECTION_STRENGTH_OFFSET = CloudShadowBindingAbi.CLOUD_COLOR_AND_REFLECTION_STRENGTH_OFFSET; // 416
    public static final int CLOUD_CONTRACT_OFFSET = CloudShadowBindingAbi.CLOUD_CONTRACT_OFFSET;                         // 432
    public static final int SKY_REFLECTION_COLOR_AND_HORIZON_STRENGTH_OFFSET = CloudShadowBindingAbi.SKY_REFLECTION_COLOR_AND_HORIZON_STRENGTH_OFFSET; // 448
    public static final int HORIZON_REFLECTION_COLOR_AND_CLOUD_FOG_END_OFFSET = CloudShadowBindingAbi.HORIZON_REFLECTION_COLOR_AND_CLOUD_FOG_END_OFFSET; // 464
    public static final int WATER_STILL_SPRITE_UV_OFFSET = 480;
    public static final int WATER_FLOW_SPRITE_UV_OFFSET = 496;
    /** STYLE-2: Data-driven style optics, GI and Thin SSS uniforms (16-byte float4 aligned). */
    public static final int STYLE_WATER_OPTICS_0_OFFSET = 512;
    public static final int STYLE_WATER_OPTICS_1_OFFSET = 528;
    public static final int STYLE_WATER_OPTICS_2_OFFSET = 544;
    public static final int STYLE_WATER_ABSORPTION_OFFSET = 560;
    public static final int STYLE_LIGHTING_AND_SSS_OFFSET = 576;
    /** STAGE 3B: blocklight tint/intensity (592), GI bounce saturation / emissive / wetness / wave scale (608), wave speed (624). */
    public static final int STYLE_BLOCKLIGHT_AND_GI_OFFSET = 592;
    public static final int STYLE_SURFACE_AND_WAVE_OFFSET = 608;
    public static final int STYLE_WATER_TIMING_EXT_OFFSET = 624;
    public static final int STYLE_RESERVED_0_OFFSET = STYLE_BLOCKLIGHT_AND_GI_OFFSET;
    public static final int STYLE_RESERVED_1_OFFSET = STYLE_SURFACE_AND_WAVE_OFFSET;
    public static final int STYLE_RESERVED_2_OFFSET = STYLE_WATER_TIMING_EXT_OFFSET;
    public static final int CLOUD_CONTRACT_VERSION = CloudShadowBindingAbi.VERSION;
    /** Fourth lanes carry the immutable-packet rotation and weather-attenuated star radiance. */
    public static final int WATER_STAR_SINE_OFFSET = AMBIENT_RADIANCE_OFFSET + 12;
    public static final int WATER_STAR_COSINE_OFFSET = SKY_IRRADIANCE_OFFSET + 12;
    public static final int WATER_STAR_RADIANCE_OFFSET = STYLE_LIGHTING_AND_SSS_OFFSET + 12;

    private static final int[] SHADOW_TEXTURE_SLOTS = {
            SHADOW_TEXTURE_0_SLOT,
            SHADOW_TEXTURE_1_SLOT,
            SHADOW_TEXTURE_2_SLOT
    };

    private EnvironmentShadowBindingAbi() {
    }

    public static int[] shadowTextureSlots() {
        return SHADOW_TEXTURE_SLOTS.clone();
    }

    public static boolean ownsShadowTextureSlot(final int slot) {
        return Arrays.stream(SHADOW_TEXTURE_SLOTS).anyMatch(candidate -> candidate == slot);
    }
}
