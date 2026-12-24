package com.metallum.client.lighting;

import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.SaplingBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.WeatheringCopper;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Objects;

/**
 * Allocation-free L8 defaults for terrain surface materials.
 *
 * <p>The compact Sodium vertex contract has one conditionally-free semantic bit: exact emission
 * only consumes it when surface emission is non-zero. Non-emissive terrain uses that bit together
 * with version-locked base values to distinguish metal, smooth dielectric, water, glass,
 * stone, wood, and porous surfaces.
 * Unknown terrain fails safely to dielectric unless the remesher identifies a genuine translucent
 * render pass. Fragment alpha is deliberately not a material classifier: foliage, grass overlays,
 * and their mip levels are alpha-tested but not glass.</p>
 */
public final class SurfaceMaterialPolicy {
    // Reserved cutout base 7. The two codes distinguish stock hot and soul flames
    // independently of ordinary emissive masks and the world light registry.
    public static final int FLAME_MATERIAL_CARRIER = 0x3f;
    public static final int SOUL_FLAME_MATERIAL_CARRIER = 0x37;
    // All stock cave vines share the leaf carrier. Only fruit adds the level-13 mask.
    public static final int CAVE_VINE_CARRIER = 0x2f;
    public static final int GLOW_BERRY_CARRIER = 0xef;

    public static int flameEmission(int light) {
        return light <= 0 ? 0 : light <= 10 ? 6 : 7;
    }

    public static int flameCarrier(int emission) {
        return emission == 6 ? SOUL_FLAME_MATERIAL_CARRIER : FLAME_MATERIAL_CARRIER;
    }
    // Exact base 6 reserves the emission nibble for non-emissive surface variants.
    public static final int ICE_MATERIAL_CARRIER = 0x8e;
    public static final int PACKED_ICE_MATERIAL_CARRIER = 0x96;
    public static final float RAIN_FACING_START = 0.55f;
    public static final float RAIN_FACING_FULL = 0.85f;
    public static final float RAIN_WETTING_RESPONSE_SECONDS = 1.25f;
    public static final float RAIN_DRYING_RESPONSE_SECONDS = 4.0f;
    public static final float RAIN_WETNESS_EPSILON = 0.01f;
    private static final float RAIN_WETNESS_MINIMUM_INTENSITY = 0.80f;

    public static boolean isIceMaterialCarrier(final int tag) {
        return tag == ICE_MATERIAL_CARRIER || tag == PACKED_ICE_MATERIAL_CARRIER;
    }

    public static boolean isTerrainFlame(final BlockState state) {
        return state != null && (state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE));
    }

    public enum Kind {
        DIELECTRIC,
        STONE,
        WOOD,
        POROUS,
        SMOOTH_DIELECTRIC,
        METAL,
        GLASS,
        WATER,
        ICE,
        PACKED_ICE
    }

    /** Shared GI/L8 policy for the bounded voxel-reflection receiver. */
    public enum VoxelReflectionMode {
        NONE,
        WET_ONLY,
        INTRINSIC
    }

    public record Descriptor(
            Kind kind,
            float roughness,
            float wetRoughnessTarget,
            float wetSpecularScale,
            float albedoRoughnessAmplitude,
            float wetAlbedoScale,
            float metalness,
            float dielectricF0,
            float transmission,
            float absorptionRed,
            float absorptionGreen,
            float absorptionBlue,
            float reactiveWeight
    ) {
        public Descriptor {
            Objects.requireNonNull(kind, "kind");
            requireUnit(roughness, "roughness");
            requireUnit(wetRoughnessTarget, "wet roughness target");
            requireUnit(wetSpecularScale, "wet specular scale");
            requireUnit(albedoRoughnessAmplitude, "albedo roughness amplitude");
            requireUnit(wetAlbedoScale, "wet albedo scale");
            requireUnit(metalness, "metalness");
            requireUnit(dielectricF0, "dielectric F0");
            requireUnit(transmission, "transmission");
            requireNonNegative(absorptionRed, "red absorption");
            requireNonNegative(absorptionGreen, "green absorption");
            requireNonNegative(absorptionBlue, "blue absorption");
            requireUnit(reactiveWeight, "reactive weight");
        }
    }

    public static final Descriptor DIELECTRIC = new Descriptor(
            Kind.DIELECTRIC, 0.68f, 0.50f, 0.28f, 0.060f, 0.80f,
            0.0f, 0.04f, 0.0f,
            0.0f, 0.0f, 0.0f, 0.0f
    );
    public static final Descriptor STONE = new Descriptor(
            Kind.STONE, 0.70f, 0.28f, 0.78f, 0.050f, 0.84f,
            0.0f, 0.04f, 0.0f,
            0.0f, 0.0f, 0.0f, 0.0f
    );
    public static final Descriptor WOOD = new Descriptor(
            Kind.WOOD, 0.72f, 0.42f, 0.48f, 0.050f, 0.82f,
            0.0f, 0.04f, 0.0f,
            0.0f, 0.0f, 0.0f, 0.0f
    );
    public static final Descriptor POROUS = new Descriptor(
            Kind.POROUS, 0.80f, 0.72f, 0.10f, 0.025f, 0.92f,
            0.0f, 0.04f, 0.0f,
            0.0f, 0.0f, 0.0f, 0.0f
    );
    public static final Descriptor SMOOTH_DIELECTRIC = new Descriptor(
            Kind.SMOOTH_DIELECTRIC, 0.24f, 0.16f, 0.85f, 0.020f, 0.90f,
            0.0f, 0.04f, 0.0f,
            0.0f, 0.0f, 0.0f, 0.12f
    );
    public static final Descriptor METAL = new Descriptor(
            Kind.METAL, 0.22f, 0.14f, 0.95f, 0.015f, 0.92f,
            0.92f, 0.04f, 0.0f,
            0.0f, 0.0f, 0.0f, 0.18f
    );
    public static final Descriptor GLASS = new Descriptor(
            Kind.GLASS, 0.10f, 0.10f, 1.0f, 0.0f, 1.0f,
            0.0f, 0.04f, 0.92f,
            0.08f, 0.035f, 0.018f, 0.82f
    );
    public static final Descriptor ICE = new Descriptor(
            Kind.ICE, 0.12f, 0.12f, 1.0f, 0.0f, 1.0f,
            0.0f, 0.04f, 0.0f,
            0.0f, 0.0f, 0.0f, 0.16f
    );
    public static final Descriptor PACKED_ICE = new Descriptor(
            Kind.PACKED_ICE, 0.24f, 0.24f, 1.0f, 0.0f, 1.0f,
            0.0f, 0.04f, 0.0f,
            0.0f, 0.0f, 0.0f, 0.08f
    );
    public static final Descriptor WATER = new Descriptor(
            Kind.WATER, 0.075f, 0.075f, 1.0f, 0.0f, 1.0f,
            // Keep the vanilla biome tint as the dominant signal.  Water still refracts and
            // receives the L8 specular/point-light treatment, but must not replace most of its
            // diffuse contribution with an opaque-looking optical layer.
            0.0f, 0.0204f, 0.30f,
            0.15f, 0.040f, 0.015f, 0.55f
    );

    /** Crossed flower and dry-bush quads have an upward vanilla shade intent. */
    public static boolean hasCrossPlantSkyShading(final BlockState state) {
        return state != null && (state.is(BlockTags.FLOWERS) || state.is(Blocks.DEAD_BUSH));
    }

    // Compact positions reserve face codes 1..6 and 9..14 for actual normals.
    public static final int FLOWER = 7;
    public static final int UPPER_PLANT = 8;
    public static final int GRASS = 15;

    /** Called for crossed cutouts only. Keep leaves, solid grass blocks and stems rigid. */
    public static int plantCarrier(BlockState state) {
        if (state == null) return 0;
        boolean flower = hasCrossPlantSkyShading(state);
        if (!flower && !state.is(Blocks.SHORT_GRASS) && !state.is(Blocks.TALL_GRASS)
                && !state.is(Blocks.FERN) && !state.is(Blocks.LARGE_FERN)
                && !state.is(Blocks.SHORT_DRY_GRASS) && !state.is(Blocks.TALL_DRY_GRASS)
                && !state.is(Blocks.BUSH) && !state.is(Blocks.FIREFLY_BUSH)
                && !(state.getBlock() instanceof net.minecraft.world.level.block.SaplingBlock)) return 0;
        var half = net.minecraft.world.level.block.state.properties.BlockStateProperties.DOUBLE_BLOCK_HALF;
        if (state.hasProperty(half) && state.getValue(half)
                == net.minecraft.world.level.block.state.properties.DoubleBlockHalf.UPPER) return UPPER_PLANT;
        return flower ? FLOWER : GRASS;
    }

    private SurfaceMaterialPolicy() {
    }

    /** Sound types give vanilla and well-behaved mod blocks one stable, remesh-time metal policy. */
    public static Descriptor forBlock(final BlockState state) {
        if (state == null) {
            return DIELECTRIC;
        }
        if (state.is(Blocks.PACKED_ICE)) {
            return PACKED_ICE;
        }
        if (state.is(Blocks.ICE) || state.is(BlockTags.ICE)) {
            return ICE;
        }
        if (state.is(Blocks.REDSTONE_BLOCK)) {
            return STONE;
        }
        SoundType sound = state.getSoundType();
        if (isPatinatedCopper(state, sound)) {
            return STONE;
        }
        if (sound == SoundType.METAL
                || sound == SoundType.IRON
                || sound == SoundType.COPPER
                || sound == SoundType.COPPER_GRATE
                || sound == SoundType.COPPER_BULB
                || sound == SoundType.NETHERITE_BLOCK
                || sound == SoundType.ANVIL
                || sound == SoundType.CHAIN
                || sound == SoundType.LANTERN
                || sound == SoundType.HEAVY_CORE) {
            return METAL;
        }
        if (sound == SoundType.GLASS) {
            return GLASS;
        }
        if (sound == SoundType.AMETHYST
                || sound == SoundType.POLISHED_TUFF
                || sound == SoundType.POLISHED_DEEPSLATE) {
            return SMOOTH_DIELECTRIC;
        }
        if (isPorous(state, sound)) {
            return POROUS;
        }
        if (isWood(state, sound)) {
            return WOOD;
        }
        if (isStone(sound)) {
            return STONE;
        }
        return DIELECTRIC;
    }

    /**
     * Promotes only a genuine translucent terrain pass to the conservative glass-like fallback.
     * Cutout and cutout-mipped materials must pass {@code false}, regardless of sampled alpha.
     */
    public static Descriptor forTerrain(
            final BlockState state,
            final boolean translucentRenderPass
    ) {
        if (state != null && state.is(Blocks.WATER)) {
            return WATER;
        }
        Descriptor explicit = forBlock(state);
        return explicit == DIELECTRIC && translucentRenderPass ? GLASS : explicit;
    }

    /**
     * Canonical receiver classification. Glass keeps its separate transparent composition, while
     * porous materials stay outside the 0.25--0.35 prefiltered reflection carrier roughness band.
     */
    public static VoxelReflectionMode voxelReflectionMode(final Kind kind) {
        Objects.requireNonNull(kind, "kind");
        return switch (kind) {
            case WATER, METAL, SMOOTH_DIELECTRIC, ICE, PACKED_ICE -> VoxelReflectionMode.INTRINSIC;
            case DIELECTRIC, STONE, WOOD -> VoxelReflectionMode.WET_ONLY;
            case POROUS, GLASS -> VoxelReflectionMode.NONE;
        };
    }

    public static VoxelReflectionMode voxelReflectionMode(final Descriptor descriptor) {
        Objects.requireNonNull(descriptor, "descriptor");
        return voxelReflectionMode(descriptor.kind());
    }

    public static float wetRoughness(
            final Descriptor material,
            final float wetness,
            final float albedoLuminance
    ) {
        Objects.requireNonNull(material, "material");
        float wet = clampUnit(wetness);
        float centeredLuminance = (clampUnit(albedoLuminance) - 0.5f) * 2.0f;
        float texturedTarget = material.wetRoughnessTarget()
                - centeredLuminance * material.albedoRoughnessAmplitude();
        return Math.clamp(
                mix(material.roughness(), texturedTarget, wet),
                0.08f,
                0.95f
        );
    }

    public static float wetSpecularScale(final Descriptor material, final float wetness) {
        Objects.requireNonNull(material, "material");
        return mix(1.0f, material.wetSpecularScale(), clampUnit(wetness));
    }

    public static float wetAlbedoScale(final Descriptor material, final float wetness) {
        Objects.requireNonNull(material, "material");
        return mix(1.0f, material.wetAlbedoScale(), clampUnit(wetness));
    }

    public static float wetDielectricF0(final float dryF0, final float wetness) {
        return mix(clampUnit(dryF0), 0.025f, clampUnit(wetness));
    }

    /**
     * Stable remesh/shader contract for rain accumulation. Vertical and near-vertical faces are
     * dry; upward slopes transition smoothly so roofs still receive rain without letting an
     * unstable screen derivative activate wet optics along primitive edges.
     */
    public static float rainExposure(final float worldNormalY) {
        if (!Float.isFinite(worldNormalY)) {
            throw new IllegalArgumentException("world normal Y must be finite");
        }
        float amount = Math.clamp(
                (worldNormalY - RAIN_FACING_START) / (RAIN_FACING_FULL - RAIN_FACING_START),
                0.0f,
                1.0f
        );
        return amount * amount * (3.0f - 2.0f * amount);
    }

    /**
     * Frame-rate-independent rain-film response for the L8 material packet. Wetting is quick,
     * while drying retains a short visual tail so weather changes do not toggle wet optics.
     */
    public static float smoothRainWetness(
            final float currentWetness,
            final float targetRain,
            final float deltaSeconds
    ) {
        float current = clampUnit(currentWetness);
        float target = clampUnit(targetRain);
        if (!Float.isFinite(deltaSeconds) || deltaSeconds < 0.0f) {
            throw new IllegalArgumentException("delta seconds must be finite and non-negative");
        }
        float responseSeconds = target > current
                ? RAIN_WETTING_RESPONSE_SECONDS : RAIN_DRYING_RESPONSE_SECONDS;
        float blend = 1.0f - (float) Math.exp(-deltaSeconds / responseSeconds);
        float next = mix(current, target, blend);
        return Math.abs(next - target) <= RAIN_WETNESS_EPSILON ? target : next;
    }

    /**
     * Maps Minecraft's interpolated rain level to a deliberately narrow L8 film range. Rain
     * intensity remains visible without making light rain look almost dry; exact zero is retained
     * so the smoothed film can finish drying and leave the shader's wet-only path.
     */
    public static float rainWetnessTarget(final float interpolatedRainLevel) {
        float rain = clampUnit(interpolatedRainLevel);
        return rain == 0.0f
                ? 0.0f
                : mix(RAIN_WETNESS_MINIMUM_INTENSITY, 1.0f, rain);
    }

    public static float schlickFresnel(final float f0, final float nDotV) {
        float base = clampUnit(f0);
        float grazing = 1.0f - clampUnit(nDotV);
        float grazing2 = grazing * grazing;
        float grazing5 = grazing2 * grazing2 * grazing;
        return base + (1.0f - base) * grazing5;
    }

    public static float ggxDistribution(final float nDotH, final float roughness) {
        float boundedRoughness = Math.max(clampUnit(roughness), 0.045f);
        float alpha = boundedRoughness * boundedRoughness;
        float alpha2 = alpha * alpha;
        float boundedNdotH = clampUnit(nDotH);
        float denominator = boundedNdotH * boundedNdotH * (alpha2 - 1.0f) + 1.0f;
        return alpha2 / ((float) Math.PI * denominator * denominator + 1.0e-6f);
    }

    public static float beerLambert(final float absorption, final float distance) {
        if (!Float.isFinite(absorption) || absorption < 0.0f
                || !Float.isFinite(distance) || distance < 0.0f) {
            throw new IllegalArgumentException("Beer-Lambert inputs must be finite and non-negative");
        }
        return (float) Math.exp(-absorption * distance);
    }

    private static boolean isPatinatedCopper(final BlockState state, final SoundType sound) {
        if (sound != SoundType.COPPER
                && sound != SoundType.COPPER_GRATE
                && sound != SoundType.COPPER_BULB) {
            return false;
        }
        if (state.getBlock() instanceof WeatheringCopper weathering) {
            WeatheringCopper.WeatherState age = weathering.getAge();
            if (age == WeatheringCopper.WeatherState.OXIDIZED
                    || age == WeatheringCopper.WeatherState.WEATHERED
                    || age == WeatheringCopper.WeatherState.EXPOSED) {
                return true;
            }
        }
        String descriptionId = state.getBlock().getDescriptionId();
        if (descriptionId != null) {
            String id = descriptionId.toLowerCase(java.util.Locale.ROOT);
            return id.contains("oxidized") || id.contains("weathered") || id.contains("exposed");
        }
        return false;
    }

    private static boolean isPorous(final BlockState state, final SoundType sound) {
        return state.getBlock() instanceof LeavesBlock
                || state.is(BlockTags.LEAVES)
                || state.getBlock() instanceof SaplingBlock
                || state.is(BlockTags.WOOL)
                || state.is(BlockTags.WOOL_CARPETS)
                || state.is(BlockTags.FLOWERS)
                || state.is(BlockTags.CROPS)
                || state.getBlock() instanceof BushBlock
                || sound == SoundType.SNOW
                || sound == SoundType.POWDER_SNOW
                || sound == SoundType.VINE
                || sound == SoundType.CROP
                || sound == SoundType.HARD_CROP
                || sound == SoundType.NETHER_WART
                || sound == SoundType.ROOTS
                || sound == SoundType.NETHER_SPROUTS
                || sound == SoundType.MOSS
                || sound == SoundType.MOSS_CARPET
                || sound == SoundType.GLOW_LICHEN
                || sound == SoundType.HANGING_ROOTS
                || sound == SoundType.SPORE_BLOSSOM
                || sound == SoundType.CAVE_VINES
                || sound == SoundType.AZALEA_LEAVES
                || sound == SoundType.CHERRY_LEAVES;
    }

    private static boolean isWood(final BlockState state, final SoundType sound) {
        return state.is(BlockTags.PLANKS)
                || state.is(BlockTags.LOGS)
                || state.is(BlockTags.WOODEN_STAIRS)
                || state.is(BlockTags.WOODEN_SLABS)
                || state.is(BlockTags.WOODEN_FENCES)
                || state.is(BlockTags.WOODEN_DOORS)
                || state.is(BlockTags.WOODEN_TRAPDOORS)
                || sound == SoundType.WOOD
                || sound == SoundType.BAMBOO_WOOD
                || sound == SoundType.NETHER_WOOD
                || sound == SoundType.CHERRY_WOOD
                || sound == SoundType.HANGING_SIGN
                || sound == SoundType.NETHER_WOOD_HANGING_SIGN
                || sound == SoundType.BAMBOO_WOOD_HANGING_SIGN
                || sound == SoundType.CHERRY_WOOD_HANGING_SIGN
                || sound == SoundType.CHISELED_BOOKSHELF
                || sound == SoundType.SHELF
                || sound == SoundType.LADDER;
    }

    private static boolean isStone(final SoundType sound) {
        return sound == SoundType.STONE
                || sound == SoundType.DEEPSLATE
                || sound == SoundType.DEEPSLATE_BRICKS
                || sound == SoundType.DEEPSLATE_TILES
                || sound == SoundType.TUFF
                || sound == SoundType.TUFF_BRICKS
                || sound == SoundType.CALCITE
                || sound == SoundType.DRIPSTONE_BLOCK
                || sound == SoundType.POINTED_DRIPSTONE
                || sound == SoundType.BASALT
                || sound == SoundType.NETHER_BRICKS
                || sound == SoundType.MUD_BRICKS
                || sound == SoundType.PACKED_MUD
                || sound == SoundType.RESIN_BRICKS;
    }

    private static float clampUnit(final float value) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException("value must be finite");
        }
        return Math.clamp(value, 0.0f, 1.0f);
    }

    private static float mix(final float start, final float end, final float amount) {
        return start + (end - start) * amount;
    }

    private static void requireUnit(final float value, final String label) {
        if (!Float.isFinite(value) || value < 0.0f || value > 1.0f) {
            throw new IllegalArgumentException(label + " must be in [0, 1]");
        }
    }

    private static void requireNonNegative(final float value, final String label) {
        if (!Float.isFinite(value) || value < 0.0f) {
            throw new IllegalArgumentException(label + " must be finite and non-negative");
        }
    }
}
