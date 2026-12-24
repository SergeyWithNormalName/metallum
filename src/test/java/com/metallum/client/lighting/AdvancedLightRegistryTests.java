package com.metallum.client.lighting;

import com.metallum.client.renderer.DistantLightGrouping;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.metallum.client.compat.sodium.SodiumHdrSemantic;
import com.metallum.client.hdr.HeldItemEmission;
import com.metallum.client.renderer.AdvancedLightingLayout;
import com.metallum.client.renderer.temporal.FrameCapture;
import com.metallum.client.renderer.temporal.FrameState;
import com.metallum.client.renderer.temporal.Matrix4;
import com.metallum.client.voxel.VoxelMaterialClass;
import com.metallum.client.voxel.VoxelMaterialDescriptor;
import com.metallum.client.voxel.VoxelSectionSnapshot;
import com.metallum.client.voxel.VoxelShapeEncoder;
import com.metallum.client.voxel.VoxelSubdivision;
import net.minecraft.SharedConstants;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CaveVines;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.Items;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Dependency-light race/property validation for the complete Java registry slice. */
public final class AdvancedLightRegistryTests {
    private static final String DIMENSION = "minecraft:overworld";

    private AdvancedLightRegistryTests() {
    }

    public static void main(final String[] args) {
        testMinecraftEmitterPolicy();
        testEquivalentNonzeroBlockLightUpdates();
        testBlockLightReductionEpoch();
        testNonEmittingEditsKeepStaticSources();
        testDenseBlockCompaction();
        testDenseStaticShadowGroups();
        testProductionBroadGroupsProtectNearbyEmitters();
        testAdaptiveFineShadowGroups();
        testDistantStaticShadowGroups();
        testBroadDistantStaticShadowGroups();
        testProductionDistantLightGrouping();
        testSodiumVisibilityCameraSection();
        testSodiumVisibilityBoundsAndCache();
        testDirectLightFrustumClassification();
        testDirectFrameCompactsBackgroundGpuWork();
        testFullCandidatePoolCameraStability();
        testVisibleOverflowPrefersNearestMembership();
        testDirectUploadProtectsCloseLightBeforeClusterCap();
        testExactStaticScanAndSectionCap();
        testOverrideRacePermutations();
        testReplacementAndStaleDeleteOwnership();
        testWorldReloadAndUnloadLifecycle();
        testLifecycleOwnerSurvivesWorldTokenRotationPermutations();
        testLifecycleSafeCapacityOverflow();
        testDeterministicOrderingAndFrameCap();
        testRetainedAdmissionEpsilonAndInsertionPermutations();
        testRetainedAdmissionResetBoundaries();
        testDynamicCollectorBoundAndOrdering();
        testCameraHeldShadowSemantics();
        testPinnedDynamicExtractionHookDescriptor();
        testBlockOverridesDoNotStartStaticRegistryWork();
        testDisabledCollectionPathIsZeroWork();
        testReadinessCoverage();
        testRegistryFailureAdmissionGate();
        testStaleRegistryFailureCannotPoisonResetAdmission();
        testUnlockedSnapshotConsistencyAndZeroDrift();
        System.out.println("Advanced light registry L3 race/bounds/property tests passed");
    }

    private static void testMinecraftEmitterPolicy() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        int emittingBlockIds = 0;
        for (Holder.Reference<Block> reference : BuiltInRegistries.BLOCK.listElements().toList()) {
            boolean blockEmits = false;
            for (BlockState state : reference.value().getStateDefinition().getPossibleStates()) {
                int emission = MinecraftLightPolicy.effectiveEmission(state);
                LightTemplate template = MinecraftLightPolicy.block(state, 10, 20, 30);
                if (emission == 0) {
                    require(template == null,
                            "zero-emission state produced an Advanced light: " + reference.key());
                    continue;
                }
                blockEmits = true;
                float normalized = emission / 15.0F;
                float expectedIntensity = 0.15F
                        + 3.0F * normalized * (float) Math.sqrt(normalized);
                require(template != null
                                && template.x() == 10.5
                                && template.y() == 20.5
                                && template.z() == 30.5
                                && close(template.radius(), 1.5F + 0.75F * emission)
                                && close(template.intensity(), expectedIntensity)
                                && template.priority()
                                == MinecraftLightPolicy.priorityForEmission(emission)
                                && template.fullCubeEmitter() == state.isSolidRender(),
                        "emitting state lost its data-driven level: " + reference.key()
                                + " emission=" + emission);
            }
            if (blockEmits) {
                emittingBlockIds++;
            }
        }
        require(emittingBlockIds == 109,
                "Minecraft 26.2 vanilla emitter census changed: " + emittingBlockIds);

        require(MinecraftLightPolicy.block(Blocks.SOUL_TORCH.defaultBlockState(), 0, 0, 0)
                        != null
                        && !MinecraftLightPolicy.block(
                        Blocks.SOUL_TORCH.defaultBlockState(), 0, 0, 0
                ).denseCellEligible()
                        && !MinecraftLightPolicy.block(
                        Blocks.SOUL_TORCH.defaultBlockState(), 0, 0, 0
                ).fullCubeEmitter()
                        && MinecraftLightPolicy.effectiveEmission(
                        Blocks.SOUL_TORCH.defaultBlockState()) == 10,
                "lower-emission soul torch was filtered out");
        int mask = com.metallum.client.lighting.shader.AdvancedLightingBindingAbi.LIGHT_EMITTER_SHAPE_MASK;
        int[] expectedFlags = {0, 8, 32, 64, 96, 128, 160, 192};
        for (var shape : LightTemplate.EmitterShape.values()) {
            require(shape.flags == expectedFlags[shape.ordinal()] && ((shape.flags | 0x17) & mask) == shape.flags,
                    "cluster metadata changed " + shape);
        }
        require(MinecraftLightPolicy.heldEmitterShape(Items.TORCH) == LightTemplate.EmitterShape.TORCH
                        && MinecraftLightPolicy.heldEmitterShape(Items.SOUL_TORCH) == LightTemplate.EmitterShape.TORCH
                        && MinecraftLightPolicy.heldEmitterShape(Items.LANTERN) == LightTemplate.EmitterShape.LANTERN
                        && MinecraftLightPolicy.heldEmitterShape(Items.GLOWSTONE) == LightTemplate.EmitterShape.CUBE
                        && MinecraftLightPolicy.heldEmitterShape(Items.AIR) == LightTemplate.EmitterShape.NONE,
                "Camera-held light must retain the shape of the selected hand's emitter");
        var wall = Blocks.WALL_TORCH.defaultBlockState();
        for (var facing : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            var state = wall.setValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING, facing);
            var source = MinecraftLightPolicy.block(state, 1, 2, 3).materialize(4, 1).withGeneration(2);
            require(source.emitterShape().name().equals(facing.name()) && source.x() == 1.5
                            && source.y() == 2.5 && source.z() == 3.5,
                    "wall torch glint must follow the flame without moving the shadow origin");
        }
        require(MinecraftLightPolicy.block(Blocks.SOUL_TORCH.defaultBlockState(), 0, 0, 0).emitterShape()
                        == LightTemplate.EmitterShape.TORCH
                        && MinecraftLightPolicy.block(Blocks.LANTERN.defaultBlockState(), 0, 0, 0).emitterShape()
                        == LightTemplate.EmitterShape.LANTERN
                        && MinecraftLightPolicy.block(Blocks.GLOWSTONE.defaultBlockState(), 0, 0, 0).fullCubeEmitter(),
                "compact and full emitter shapes");
        require(HeldItemEmission.surfaceEmission(
                        Items.TORCH,
                        ItemDisplayContext.FIRST_PERSON_RIGHT_HAND
                ) == Blocks.TORCH.defaultBlockState().getLightEmission(),
                "held torch surface emission diverged from its dynamic-light block policy");
        require(HeldItemEmission.surfaceEmission(
                        Items.GLOWSTONE,
                        ItemDisplayContext.GROUND
                ) == Blocks.GLOWSTONE.defaultBlockState().getLightEmission(),
                "dropped glowstone surface emission diverged from its dynamic-light block policy");
        require(HeldItemEmission.surfaceEmission(
                        Items.STONE,
                        ItemDisplayContext.GROUND
                ) == 0,
                "non-emitting dropped block received surface emission");
        require(HeldItemEmission.surfaceEmission(
                        Items.TORCH,
                        ItemDisplayContext.GUI
                ) == 0,
                "held torch surface emission leaked into GUI rendering");
        require(MinecraftLightPolicy.block(Blocks.LAVA.defaultBlockState(), 0, 0, 0)
                        != null
                        && MinecraftLightPolicy.block(
                        Blocks.LAVA.defaultBlockState(), 0, 0, 0
                ).denseCellEligible()
                        && MinecraftLightPolicy.effectiveEmission(Blocks.LAVA.defaultBlockState())
                        == 15,
                "lava block/fluid cell did not resolve to one mergeable emitting template");
        require(MinecraftLightPolicy.block(Blocks.GLOWSTONE.defaultBlockState(), 0, 0, 0)
                        .fullCubeEmitter(),
                "full-cube glowstone lost area-emitter metadata");
        for (var block : List.of(Blocks.GLOWSTONE, Blocks.SHROOMLIGHT)) {
            var state = block.defaultBlockState();
            LightTemplate direct = MinecraftLightPolicy.block(state, 0, 0, 0);
            float[] seed = MinecraftLightPolicy.linearEmissionColor(state);
            require(direct != null && direct.red() > 1.0f
                            && seed[0] == 1.0f && seed[1] <= 1.0f && seed[2] <= 1.0f,
                    "Direct emitter gain leaked into the normalized GI palette");
        }
        require(MinecraftLightPolicy.block(Blocks.WATER.defaultBlockState(), 0, 0, 0)
                        == null,
                "non-emissive fluid produced an Advanced light");

        BlockState smallBud = Blocks.SMALL_AMETHYST_BUD.defaultBlockState();
        BlockState mediumBud = Blocks.MEDIUM_AMETHYST_BUD.defaultBlockState();
        BlockState largeBud = Blocks.LARGE_AMETHYST_BUD.defaultBlockState();
        BlockState cluster = Blocks.AMETHYST_CLUSTER.defaultBlockState();
        require(SodiumHdrSemantic.surfaceEmission(smallBud, smallBud.getLightEmission(), false) == 1
                        && SodiumHdrSemantic.surfaceEmission(mediumBud, mediumBud.getLightEmission(), false) == 2
                        && SodiumHdrSemantic.surfaceEmission(largeBud, largeBud.getLightEmission(), false) == 2
                        && SodiumHdrSemantic.surfaceEmission(cluster, cluster.getLightEmission(), false) == 2
                        && SodiumHdrSemantic.surfaceEmission(cluster, cluster.getLightEmission(), true) == 15,
                "amethyst surface HDR brightness should be capped without weakening exact emissives");
        LightTemplate clusterLight = MinecraftLightPolicy.block(cluster, 0, 0, 0);
        require(clusterLight != null
                        && MinecraftLightPolicy.effectiveEmission(cluster) == 5
                        && close(clusterLight.red(), 0.52F)
                        && close(clusterLight.green(), 0.30F)
                        && close(clusterLight.blue(), 1.0F),
                "amethyst surface HDR tuning must not change its violet direct light");

        float[] iceCrystalColor = MinecraftLightPolicy.linearColorForIdentifier(
                Identifier.fromNamespaceAndPath("minecraft", "ice_crystal"));
        require(iceCrystalColor[2] > iceCrystalColor[1] && iceCrystalColor[1] > iceCrystalColor[0],
                "ice crystal must cast blue light");

        float[] redstoneWall = MinecraftLightPolicy.linearColorForIdentifier(
                BuiltInRegistries.BLOCK.getKey(Blocks.REDSTONE_WALL_TORCH));
        require(close(redstoneWall[0], 1.0F)
                        && close(redstoneWall[1], 0.012F)
                        && close(redstoneWall[2], 0.003F),
                "redstone wall torch no longer shares the redstone hue");
        float[] firefly = MinecraftLightPolicy.linearColorForIdentifier(
                BuiltInRegistries.BLOCK.getKey(Blocks.FIREFLY_BUSH));
        require(!close(firefly[1], 0.08F) || !close(firefly[2], 0.004F),
                "firefly bush was misclassified as fire");
        float[] unknownMod = MinecraftLightPolicy.linearColorForIdentifier(
                Identifier.fromNamespaceAndPath("example", "soul_fire"));
        require(close(unknownMod[0], 1.0F)
                        && close(unknownMod[1], 1.0F)
                        && close(unknownMod[2], 1.0F),
                "unknown mod emitter did not receive the neutral compatibility fallback");
        float[] netherPortal = MinecraftLightPolicy.linearColorForIdentifier(
                BuiltInRegistries.BLOCK.getKey(Blocks.NETHER_PORTAL));
        require(close(netherPortal[0], 0.58F)
                        && close(netherPortal[1], 0.025F)
                        && close(netherPortal[2], 1.0F),
                "nether portal block does not emit a purple hue");
        require(MinecraftLightPolicy.priorityForEmission(1)
                        < MinecraftLightPolicy.priorityForEmission(15),
                "a dim held block can still outrank a full-brightness placed emitter");
    }

    private static void testNonEmittingEditsKeepStaticSources() {
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        Object world = new Object();
        long key = 31L;
        LightTemplate torch = MinecraftLightPolicy.block(Blocks.TORCH.defaultBlockState(), 1, 0, 0);
        LightTemplate second = MinecraftLightPolicy.block(Blocks.TORCH.defaultBlockState(), 2, 0, 0);
        var first = registry.beginSectionTask(world, DIMENSION, key);
        require(registry.publishAccepted(candidate(first, Map.of(1, torch))), "initial emitter rejected");
        var stable = registry.staticSourceStateForGi(DIMENSION);
        var old = registry.beginSectionTask(world, DIMENSION, key);
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState stone = Blocks.STONE.defaultBlockState();
        for (int edit = 0; edit < 32; edit++) {
            var from = (edit & 1) == 0 ? air : stone;
            var to = (edit & 1) == 0 ? stone : air;
            registry.recordBlockChange(world, DIMENSION, key, 2, 99L,
                    MinecraftLightPolicy.block(to, 2, 0, 0),
                    MinecraftLightPolicy.reducesBlockEmission(from, to));
            require(stable.equals(registry.staticSourceStateForGi(DIMENSION))
                            && registry.snapshotForFrame(0, 0, 0, 8).lights().size() == 1,
                    "an unlit transition touched the static source field");
        }
        require(registry.publishAccepted(candidate(old, Map.of(1, torch)))
                        && stable.equals(registry.staticSourceStateForGi(DIMENSION)),
                "a late identical mesh triggered a source rehash");
        var rebuilt = registry.beginSectionTask(world, DIMENSION, key);
        require(rebuilt.baseEpoch() > old.baseEpoch()
                        && registry.publishAccepted(candidate(rebuilt, Map.of(1, torch)))
                        && stable.equals(registry.staticSourceStateForGi(DIMENSION)),
                "consuming a dark tombstone invalidated static source identity");

        // An older worker can carry a light that the committed world no longer has.
        var delayed = registry.beginSectionTask(world, DIMENSION, key);
        registry.recordBlockChange(world, DIMENSION, key, 2, 99L, null, false);
        require(registry.publishAccepted(candidate(delayed, Map.of(1, torch, 2, second)))
                        && registry.snapshotForFrame(0, 0, 0, 8).lights().size() == 1,
                "dark edit lost its tombstone against a stale emitting mesh");
        var masked = registry.staticSourceStateForGi(DIMENSION);
        var fresh = registry.beginSectionTask(world, DIMENSION, key);
        require(registry.publishAccepted(candidate(fresh, Map.of(1, torch, 2, second)))
                        && registry.snapshotForFrame(0, 0, 0, 8).lights().size() == 2
                        && !masked.equals(registry.staticSourceStateForGi(DIMENSION)),
                "expiring a tombstone over a late base emitter did not invalidate GI");
        var visible = registry.staticSourceStateForGi(DIMENSION);
        registry.recordBlockChange(world, DIMENSION, key, 2, 99L, null, false);
        require(!visible.equals(registry.staticSourceStateForGi(DIMENSION))
                        && registry.snapshotForFrame(0, 0, 0, 8).lights().size() == 1,
                "a stale resident light survived an unlit transition");
    }

    private static void testBlockLightReductionEpoch() {
        BlockState air = Blocks.AIR.defaultBlockState();
        BlockState fire = Blocks.FIRE.defaultBlockState();
        BlockState soulFire = Blocks.SOUL_FIRE.defaultBlockState();
        require(MinecraftLightPolicy.reducesBlockEmission(fire, air)
                        && MinecraftLightPolicy.reducesBlockEmission(fire, soulFire)
                        && !MinecraftLightPolicy.reducesBlockEmission(air, fire)
                        && !MinecraftLightPolicy.reducesBlockEmission(fire, fire),
                "Only changes that remove prior emitter radiance should invalidate GI history");

        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        Object world = new Object();
        LightWorldToken token = registry.openWorld(world, DIMENSION);
        LightTemplate light = MinecraftLightPolicy.block(fire, 0, 0, 0);
        registry.recordBlockChange(world, DIMENSION, 0L, 0, 1L, light, false);
        require(registry.blockLightReductionEpochForGi(token) == 0L,
                "Adding fire invalidated receiver history");
        registry.recordBlockChange(world, DIMENSION, 0L, 0, 1L, null, true);
        long extinguishedEpoch = registry.staticSourceStateForGi(DIMENSION).registryEpoch();
        registry.recordBlockChange(world, DIMENSION, 0L, 1, 2L, light, false);
        require(registry.blockLightReductionEpochForGi(token) == extinguishedEpoch,
                "A later light addition lost the removal marker");
        long[] sections = new long[AdvancedLightRegistry.GI_REDUCTION_HISTORY_LIMIT];
        require(registry.copyBlockLightReductionSectionsForGi(token, 0L, sections) == 1 && sections[0] == 0L,
                "The reduction footprint must survive a later light addition");
        require(registry.copyBlockLightReductionSectionsForGi(token, extinguishedEpoch, sections) == 0,
                "An acknowledged reduction cannot hide receiver coverage again");
        for (int index = 0; index < sections.length; index++) {
            registry.recordBlockChange(world, DIMENSION, 10L + index, 0, 3L + index, null, true);
        }
        require(registry.copyBlockLightReductionSectionsForGi(token, 0L, sections) == -1,
                "An overwritten, unacknowledged reduction cannot certify partial history");
        require(registry.copyBlockLightReductionSectionsForGi(token, extinguishedEpoch, sections)
                        == sections.length,
                "An overwritten, acknowledged reduction must not invalidate the remaining journal");
        LightWorldToken replacementWorld = registry.openWorld(new Object(), DIMENSION);
        require(registry.copyBlockLightReductionSectionsForGi(token, extinguishedEpoch, sections) == -1,
                "A different world's reduction history cannot certify this receiver");
        require(registry.blockLightReductionEpochForGi(token) == 0L
                        && registry.blockLightReductionEpochForGi(replacementWorld) == 0L,
                "A previous world's light removal reached the new world");
    }

    private static void testEquivalentNonzeroBlockLightUpdates() {
        BlockState lavaLevelZero = Blocks.LAVA.defaultBlockState();
        BlockState lavaLevelOne = lavaLevelZero.setValue(LiquidBlock.LEVEL, 1);
        BlockState lavaLevelSeven = lavaLevelZero.setValue(LiquidBlock.LEVEL, 7);
        for (int level = 0; level <= 15; level++) {
            BlockState levelledLava = lavaLevelZero.setValue(LiquidBlock.LEVEL, level);
            require(levelledLava.getLightEmission() > 0
                            && MinecraftLightPolicy.hasEquivalentNonZeroBlockLightProfile(
                            lavaLevelZero, levelledLava
                    ) && MinecraftLightPolicy.hasEquivalentNonZeroBlockLightProfile(
                            levelledLava, lavaLevelZero
                    ),
                    "lava level " + level + " lost its identical non-zero L3 profile");
        }
        require(!MinecraftLightPolicy.hasEquivalentNonZeroBlockLightProfile(
                        lavaLevelZero, Blocks.AIR.defaultBlockState()
                ) && !MinecraftLightPolicy.hasEquivalentNonZeroBlockLightProfile(
                        Blocks.AIR.defaultBlockState(), lavaLevelZero
                ) && !MinecraftLightPolicy.hasEquivalentNonZeroBlockLightProfile(
                        lavaLevelZero, Blocks.MAGMA_BLOCK.defaultBlockState()
                ) && !MinecraftLightPolicy.hasEquivalentNonZeroBlockLightProfile(
                        lavaLevelZero, Blocks.TORCH.defaultBlockState()
                ) && !MinecraftLightPolicy.hasEquivalentNonZeroBlockLightProfile(
                        Blocks.STONE.defaultBlockState(), Blocks.WATER.defaultBlockState()
                ) && !MinecraftLightPolicy.hasEquivalentNonZeroBlockLightProfile(
                        null, lavaLevelZero
                ) && !MinecraftLightPolicy.hasEquivalentNonZeroBlockLightProfile(
                        lavaLevelZero, null
                ),
                "non-equivalent, non-emissive or absent block states skipped an L3 mutation");

        final int transitionCount = 512;
        final long sectionKey = 901L;
        AdvancedLightRegistry skippedRegistry = new AdvancedLightRegistry();
        Object skippedWorld = new Object();
        publishDenseLavaSection(skippedRegistry, skippedWorld, sectionKey, lavaLevelZero);
        LightFrameSnapshot beforeSkipped = skippedRegistry.snapshotForFrame(0, 0, 0, 4096);
        LightRegistryTelemetry beforeSkippedTelemetry = skippedRegistry.telemetry();
        for (int update = 0; update < transitionCount; update++) {
            int localIndex = update & 4095;
            int blockX = localIndex & 15;
            int blockY = localIndex >>> 8;
            int blockZ = localIndex >>> 4 & 15;
            BlockState oldState = (update & 1) == 0 ? lavaLevelOne : lavaLevelSeven;
            BlockState newState = (update & 1) == 0 ? lavaLevelSeven : lavaLevelOne;
            boolean equivalentNonZeroProfile = newState.getLightEmission() > 0
                    && MinecraftLightPolicy.hasEquivalentNonZeroBlockLightProfile(
                    oldState, newState
            );
            if (!equivalentNonZeroProfile) {
                skippedRegistry.recordBlockChange(
                        skippedWorld,
                        DIMENSION,
                        sectionKey,
                        localIndex,
                        StableLightIds.block(DIMENSION, blockX, blockY, blockZ),
                        MinecraftLightPolicy.block(newState, blockX, blockY, blockZ)
                );
            }
        }
        LightFrameSnapshot afterSkipped = skippedRegistry.snapshotForFrame(0, 0, 0, 4096);
        require(skippedRegistry.telemetry().blockOverrides()
                        == beforeSkippedTelemetry.blockOverrides()
                        && afterSkipped.registryEpoch() == beforeSkipped.registryEpoch()
                        && sameLightReferences(beforeSkipped.lights(), afterSkipped.lights()),
                "equivalent lava levels mutated L3 epoch, overrides or compacted cache");

        AdvancedLightRegistry legacyRegistry = new AdvancedLightRegistry();
        Object legacyWorld = new Object();
        publishDenseLavaSection(legacyRegistry, legacyWorld, sectionKey, lavaLevelZero);
        LightFrameSnapshot beforeLegacy = legacyRegistry.snapshotForFrame(0, 0, 0, 4096);
        for (int update = 0; update < transitionCount; update++) {
            int localIndex = update & 4095;
            int blockX = localIndex & 15;
            int blockY = localIndex >>> 8;
            int blockZ = localIndex >>> 4 & 15;
            BlockState newState = (update & 1) == 0 ? lavaLevelSeven : lavaLevelOne;
            legacyRegistry.recordBlockChange(
                    legacyWorld,
                    DIMENSION,
                    sectionKey,
                    localIndex,
                    StableLightIds.block(DIMENSION, blockX, blockY, blockZ),
                    MinecraftLightPolicy.block(newState, blockX, blockY, blockZ)
            );
        }
        LightFrameSnapshot afterLegacy = legacyRegistry.snapshotForFrame(0, 0, 0, 4096);
        require(legacyRegistry.telemetry().blockOverrides() == transitionCount
                        && afterLegacy.registryEpoch()
                        == beforeLegacy.registryEpoch() + transitionCount
                        && !sameLightReferences(beforeLegacy.lights(), afterLegacy.lights()),
                "legacy lava-level control did not expose all registry/compaction mutations");
        require(sameLightShadingInputs(afterSkipped.lights(), afterLegacy.lights()),
                "equivalent lava-level skip changed final L3 photometry, stable IDs or footprints");
    }

    private static void testDenseStaticShadowGroups() {
        ArrayList<AdvancedLight> lights = new ArrayList<>();
        for (int group = 0; group < 4; group++) {
            for (int height = 0; height < 3; height++) {
                lights.add(new AdvancedLight(1L + group * 3 + height, 1L, LightSourceKind.BLOCK,
                        group * 4 + 0.5, height + 0.5, -0.5, 12.0f, 1.0f, 0.58f, 0.055f, 2.0f, 12));
            }
        }
        AdvancedLight moving = new AdvancedLight(13, 1L, LightSourceKind.ENTITY, 0.5, 1.5, -0.5,
                12.0f, 1.0f, 0.58f, 0.055f, 2.0f, 12);
        lights.add(moving);
        Collections.shuffle(lights, new Random(41));
        DenseStaticShadowGroups groups = new DenseStaticShadowGroups(16);
        LightWorldToken overworld = new LightWorldToken(1L, DIMENSION);
        LightFrameSnapshot snapshot = new LightFrameSnapshot(1, overworld, 0, lights, 12, 1, 0);
        LightFrameSnapshot merged = groups.merge(snapshot);
        require(merged.staticLightCount() == 8 && merged.dynamicLightCount() == 1
                        && merged.lights().contains(moving),
                "Two actual endpoints per trio and the dynamic light must remain");
        for (AdvancedLight light : merged.lights()) {
            if (light != moving) {
                require(light.y() != 1.5 && light.intensity() == 3.0f,
                        "Real endpoints must conserve summed intensity and the vertical first moment");
            }
        }

        var shuffled = new ArrayList<>(lights);
        Collections.shuffle(shuffled, new Random(123));
        require(new HashSet<>(groups.merge(new LightFrameSnapshot(1, overworld, 0, shuffled, 12, 1, 0)).lights())
                        .equals(new HashSet<>(merged.lights())),
                "Changing upload order must not change the selected shadow origins or intensities");
        LightFrameSnapshot nether = new LightFrameSnapshot(
                1, new LightWorldToken(2L, "minecraft:the_nether"), 0, lights, 12, 1, 0);
        require(groups.merge(nether) == nether, "The Nether keeps exact local emission");
        LightFrameSnapshot sparse = new LightFrameSnapshot(
                1, overworld, 0, List.of(moving), 0, 1, 0);
        require(groups.merge(sparse) == sparse, "Sparse frames use their original snapshot");
    }

    private static void testProductionBroadGroupsProtectNearbyEmitters() {
        List<AdvancedLight> lights = new ArrayList<>();
        // A full block can occupy z=[2, 3) between the emitters. Same photometry and
        // the same fine cell do not prove that the three sources share visibility.
        int[] sourceDepths = {0, 1, 3};
        for (int group = 0; group < 4; group++) {
            for (int z : sourceDepths) {
                lights.add(new AdvancedLight(lights.size() + 1L, 1L, LightSourceKind.BLOCK,
                        group * 4 + 0.5, 1.5, z + 0.5,
                        12.0f, 1.0f, 0.58f, 0.055f, 2.0f, 12));
            }
        }
        LightWorldToken world = new LightWorldToken(1L, DIMENSION);
        LightFrameSnapshot source = new LightFrameSnapshot(1, world, 0, lights, lights.size(), 0, 0);
        DirectLightFrustum close = directLightFrustum(
                Matrix4.identity(), new FrameState.CameraPosition(0.5, 1.5, 4.5));
        DenseStaticShadowGroups guarded = new DenseStaticShadowGroups(16, true);
        LightFrameSnapshot near = guarded.mergeBroadDistant(source, close, null);
        require(near.lights().equals(source.lights()),
                "production broad fallback must preserve nearby possible wall-separated emitters");
        DirectLightFrustum far = directLightFrustum(
                Matrix4.identity(), new FrameState.CameraPosition(0.5, 1.5, 100.5));
        LightFrameSnapshot distant = guarded.mergeBroadDistant(source, far, null);
        require(distant.lights().size() < source.lights().size()
                        && sameIntegratedLightingEnergy(distant, source),
                "near guard must preserve distant energy-conserving grouping");
        DenseStaticShadowGroups legacy = new DenseStaticShadowGroups(16, false);
        require(legacy.mergeBroadDistant(source, close, null).lights().size() < source.lights().size(),
                "explicit adaptive-fine opt-out must preserve legacy grouping");
    }

    private static void testAdaptiveFineShadowGroups() {
        List<AdvancedLight> lights = new ArrayList<>();
        for (int group = 0; group < 4; group++) {
            addDistantColumn(lights, group * 4, 0, -1);
        }
        LightWorldToken world = new LightWorldToken(1L, DIMENSION);
        LightFrameSnapshot source = new LightFrameSnapshot(1, world, 0, lights, lights.size(), 0, 0);
        DenseStaticShadowGroups adaptive = new DenseStaticShadowGroups(16, true);
        DirectLightFrustum close = directLightFrustum(
                Matrix4.identity(), new FrameState.CameraPosition(0.5, 1.5, 5.5));
        DirectLightFrustum middle = directLightFrustum(
                Matrix4.identity(), new FrameState.CameraPosition(0.5, 1.5, 21.5));
        DirectLightFrustum distant = directLightFrustum(
                Matrix4.identity(), new FrameState.CameraPosition(0.5, 1.5, 27.5));
        require(adaptive.mergeColumns(source, close, null, DistantLightGrouping.ENCLOSED) == source,
                "Every original emitter within reach of nearby receivers retains full intensity");
        LightFrameSnapshot blend = adaptive.mergeColumns(source, middle, null, DistantLightGrouping.ENCLOSED);
        require(blend.lights().size() == lights.size() && sameIntegratedLightingEnergy(blend, source)
                        && blend.lights().get(0).stableId() == lights.get(0).stableId()
                        && blend.lights().get(1).stableId() == lights.get(1).stableId()
                        && blend.lights().get(2).stableId() == lights.get(2).stableId()
                        && blend.lights().get(0).intensity() == 2.5f
                        && blend.lights().get(1).intensity() == 1.0f
                        && blend.lights().get(2).intensity() == 2.5f,
                "Halfway through the transition, existing shadow anchors gain the faded emitter's intensity");
        require(adaptive.mergeColumns(source, distant, null, DistantLightGrouping.ENCLOSED)
                        .equals(adaptive.merge(source)),
                "At the far endpoint the steady two-anchor path removes fully faded emitters");
        require(adaptive.mergeColumns(source, middle, null, DistantLightGrouping.ENCLOSED).equals(blend)
                        && adaptive.mergeColumns(source, close, null, DistantLightGrouping.ENCLOSED) == source,
                "Returning through the band restores the same intensities and original light IDs");
    }

    private static void testDistantStaticShadowGroups() {
        LightWorldToken world = new LightWorldToken(1L, DIMENSION);
        AdvancedLight held = new AdvancedLight(13, 1L, LightSourceKind.ENTITY, 0.5, 2.5, -0.5,
                12.0f, 1.0f, 0.58f, 0.055f, 2.0f, 12, false, ShadowEmitterFootprint.empty(),
                LocalShadowSourceClass.CAMERA_HELD);
        ArrayList<AdvancedLight> lights = new ArrayList<>();
        lights.add(held);
        for (int group = 0; group < 4; group++) {
            for (int offset = 0; offset < 3; offset++) {
                lights.add(new AdvancedLight(1L + group * 3 + offset, 1L, LightSourceKind.BLOCK,
                        -11.5 + group * 8, 2.5 + offset, -46.5,
                        12.0f, 1.0f, 0.58f, 0.055f, 2.0f, 12));
            }
        }
        LightFrameSnapshot snapshot = new LightFrameSnapshot(1, world, 0, lights, 12, 1, 3);
        DenseStaticShadowGroups groups = new DenseStaticShadowGroups(16);
        LightFrameSnapshot fine = groups.merge(snapshot);
        DirectLightFrustum far = directLightFrustum(Matrix4.identity());
        LightFrameSnapshot coarse = groups.mergeDistant(snapshot, far, null);
        require(coarse.staticLightCount() == 4 && coarse.dynamicLightCount() == 1
                        && coarse.droppedLightCount() == 3 && coarse.lights().getFirst() == held,
                "A distant symmetric trio must collapse to its real center without replacing held or dropped counts");
        for (AdvancedLight light : coarse.lights().subList(1, coarse.lights().size())) {
            require(light.y() == 3.5 && light.intensity() == 6.0f && light.radius() == 12.0f
                            && light.shadowSourceClass() == LocalShadowSourceClass.STATIC_CACHE,
                    "Far anchors preserve original radius, shadow identity and summed intensity");
        }
        var shuffled = new ArrayList<>(lights.subList(1, lights.size()));
        Collections.shuffle(shuffled, new Random(17));
        shuffled.addFirst(held);
        LightFrameSnapshot reordered = new LightFrameSnapshot(1, world, 0, shuffled, 12, 1, 3);
        require(new HashSet<>(coarse.lights()).equals(new HashSet<>(groups.mergeDistant(reordered, far, null).lights())),
                "Distant anchors are stable across otherwise equivalent upload order");

        DirectLightFrustum tooClose = directLightFrustum(Matrix4.identity(), new FrameState.CameraPosition(0, 0, -36));
        require(groups.mergeDistant(snapshot, tooClose, section -> true).equals(fine),
                "Nearby receivers keep the current fine grouping even inside an enclosed sector");
        require(groups.mergeDistant(snapshot, directLightFrustum(yaw180View()), section -> true).equals(fine),
                "A distant group crossing the camera frustum follows the fine path");

        DirectLightFrustum middle = directLightFrustum(Matrix4.identity(), new FrameState.CameraPosition(0, 0, -18));
        require(groups.mergeDistant(snapshot, middle, null).equals(fine),
                "Ordinary sections keep fine grouping at the enclosed transition distance");
        long inside = net.minecraft.core.SectionPos.asLong(0, 0, -3);
        LightFrameSnapshot enclosed = fine;
        for (int frame = 0; frame < 8; frame++) {
            enclosed = groups.mergeDistant(snapshot, middle, section -> section == inside);
        }
        require(groups.enclosedGroups() > 0 && !enclosed.equals(fine),
                "Known enclosure widens the distance band and begins a progressive light transfer");
        double intensity = enclosed.lights().stream().filter(light -> light.kind() == LightSourceKind.BLOCK)
                .mapToDouble(AdvancedLight::intensity).sum();
        double moment = enclosed.lights().stream().filter(light -> light.kind() == LightSourceKind.BLOCK)
                .mapToDouble(light -> light.intensity() * light.y()).sum();
        require(Math.abs(intensity - 24.0) < 1e-5 && Math.abs(moment - 84.0) < 1e-5,
                "A distance or visibility transition must conserve total intensity and its first moment");
        LightFrameSnapshot recovering = groups.mergeDistant(snapshot, middle, null);
        require(!recovering.equals(enclosed) && !recovering.equals(fine),
                "Losing the graph ramps back to the distance-only weights");
        LightFrameSnapshot newWorld = new LightFrameSnapshot(
                1, new LightWorldToken(2L, DIMENSION), 0, lights, 12, 1, 3);
        require(groups.mergeDistant(newWorld, middle, null).equals(groups.merge(newWorld)),
                "An old graph's enclosure weights must not cross world identity");

        ArrayList<AdvancedLight> mixed = new ArrayList<>(lights);
        AdvancedLight original = mixed.get(3);
        AdvancedLight colored = new AdvancedLight(original.stableId(), original.generation(), original.kind(),
                original.x(), original.y(), original.z(), original.radius(), 0.12f,
                original.green(), original.blue(), original.intensity(), original.priority());
        mixed.set(3, colored);
        LightFrameSnapshot mixedSnapshot = new LightFrameSnapshot(1, world, 0, mixed, 12, 1, 3);
        LightFrameSnapshot mergedMixed = groups.mergeDistant(mixedSnapshot, far, section -> true);
        require(mergedMixed.lights().subList(1, 4).equals(mixed.subList(1, 4)),
                "Mixed-color sources in a far group must retain their original photometry and identities");

        ArrayList<AdvancedLight> separated = new ArrayList<>(lights);
        AdvancedLight afterGap = new AdvancedLight(original.stableId(), original.generation(), original.kind(),
                original.x(), original.y() + 2.0, original.z(), original.radius(), original.red(),
                original.green(), original.blue(), original.intensity(), original.priority());
        separated.set(3, afterGap);
        LightFrameSnapshot separatedSnapshot = new LightFrameSnapshot(1, world, 0, separated, 12, 1, 3);
        var fineSeparated = groups.merge(separatedSnapshot).lights().stream()
                .filter(light -> light.stableId() <= 3L).toList();
        var coarseSeparated = groups.mergeDistant(separatedSnapshot, far, section -> true).lights().stream()
                .filter(light -> light.stableId() <= 3L).toList();
        require(coarseSeparated.equals(fineSeparated),
                "A gap that could contain a blocker must prevent the additional distant merge");
    }

    private static void testSodiumVisibilityCameraSection() {
        long section = net.minecraft.core.SectionPos.asLong(-1, 3, -7);
        require(TerrainLightVisibility.matchesCameraSection(section, -0.001, 48.0, -112.0),
                "Negative camera coordinates must retain the current Sodium section");
        require(!TerrainLightVisibility.matchesCameraSection(section, 0.0, 48.0, -112.0),
                "A new camera section requires a new Sodium visibility snapshot");
        require(!TerrainLightVisibility.matchesCameraSection(section, -0.001, 47.999, -112.0),
                "Moving vertically into a different section invalidates visibility");
    }

    private static void testSodiumVisibilityBoundsAndCache() {
        Object owner = new Object();
        Object world = new Object();
        long cameraSection = SectionPos.asLong(0, 0, 0);
        DirectLightFrustum view = directLightFrustum(Matrix4.identity());
        AtomicInteger boxQueryCount = new AtomicInteger();
        final double[] visibleBox = new double[] {9.5, -1.0, -21.0, 11.0, 2.0, -19.0};
        TerrainLightVisibility.BoxVisibilityQuery query = (minX, minY, minZ, maxX, maxY, maxZ) -> {
            boxQueryCount.incrementAndGet();
            return maxX >= visibleBox[0] && minX <= visibleBox[3]
                    && maxY >= visibleBox[1] && minY <= visibleBox[4]
                    && maxZ >= visibleBox[2] && minZ <= visibleBox[5];
        };

        try {
            TerrainLightVisibility vis = TerrainLightVisibility.publishForTesting(
                    owner, world, cameraSection, 1, 128.0F, query, 0.0, 0.0, 0.0
            );
            require(TerrainLightVisibility.forFrame(world, view) == vis,
                    "matching test Sodium visibility snapshot was rejected");

            // 2. Invalid/null bounds and buildDistance boundary fail open cleanly.
            require(vis.mayReceiveBounds(null, view)
                            && vis.mayReceiveBounds(new DirectLightFrustum.Bounds(
                                    2.0, 0.0, -10.0, 1.0, 1.0, -9.0, 4.0), view)
                            && vis.mayReceiveBounds(new DirectLightFrustum.Bounds(
                                    0.0, 0.0, -10.0, 1.0, 1.0, -9.0, -1.0), view)
                            && vis.mayReceiveBounds(new DirectLightFrustum.Bounds(
                                    Double.NaN, 0.0, -10.0, 1.0, 1.0, -9.0, 4.0), view),
                    "invalid bounds did not fail open in mayReceiveBounds");

            DirectLightFrustum.Bounds atBuildLimit = new DirectLightFrustum.Bounds(
                    0.0, 0.0, -90.0, 1.0, 1.0, -88.0, 10.0
            );
            AdvancedLight limitLight = exactTemplate(100, 0.0, 0.0, -89.0, 10.0F, 1.0F)
                    .materialize(1L, 1L);
            require(vis.mayReceiveBounds(atBuildLimit, view) && vis.mayReceive(limitLight, view)
                            && boxQueryCount.get() == 0,
                    "buildDistance fail-open guard did not match between section bounds and light");

            // 3. Exact RECEIVER_GUARD (= 2.0) on mayReceiveBounds.
            DirectLightFrustum.Bounds guardedBounds = new DirectLightFrustum.Bounds(
                    0.0, 0.0, -20.0, 2.0, 2.0, -18.0, 4.0
            );
            // Box at x=[9.5..11.0] is outside maxX + (4.0 + 2.0) = 8.0 -> occluded.
            require(!vis.mayReceiveBounds(guardedBounds, view),
                    "bounds query missed occlusion outside radius + RECEIVER_GUARD");
            // Shift visible box inside 8.0 (outside 2.0 + 4.0 = 6.0 without guard, inside 8.0 with guard).
            visibleBox[0] = 7.5;
            visibleBox[3] = 9.0;
            require(vis.mayReceiveBounds(guardedBounds, view),
                    "mayReceiveBounds dropped RECEIVER_GUARD (= 2.0) expansion");

            // 4. Conservative soundness: if mayReceiveBounds == false, every member mayReceive == false.
            visibleBox[0] = 20.0;
            visibleBox[1] = 20.0;
            visibleBox[2] = -20.0;
            visibleBox[3] = 24.0;
            visibleBox[4] = 24.0;
            visibleBox[5] = -16.0;
            Random random = new Random(0x50D1A1L);
            for (int trial = 0; trial < 48; trial++) {
                List<AdvancedLight> lights = new ArrayList<>();
                for (int i = 0; i < 6; i++) {
                    double lx = -30.0 + random.nextDouble() * 60.0;
                    double ly = -20.0 + random.nextDouble() * 40.0;
                    double lz = -50.0 + random.nextDouble() * 40.0;
                    float r = 1.0F + random.nextFloat() * 11.0F;
                    lights.add(exactTemplate(100, lx, ly, lz, r, 1.0F)
                            .materialize(10_000L + trial * 16L + i, 1L));
                }
                DirectLightFrustum.Bounds bounds = DirectLightFrustum.boundsOf(lights);
                if (!vis.mayReceiveBounds(bounds, view)) {
                    for (AdvancedLight member : lights) {
                        require(!vis.mayReceive(member, view),
                                "mayReceiveBounds rejected a section containing a visible light");
                    }
                }
            }

            // 5. staticEpoch++ must NOT wipe RECEIVER_CACHE; only changed lights recompute.
            TerrainLightVisibility.invalidate(owner);
            boxQueryCount.set(0);
            visibleBox[0] = 0.0;
            visibleBox[1] = 0.0;
            visibleBox[2] = -22.0;
            visibleBox[3] = 2.0;
            visibleBox[4] = 2.0;
            visibleBox[5] = -20.0;
            vis = TerrainLightVisibility.publishForTesting(
                    owner, world, cameraSection, 2, 128.0F, query, 0.0, 0.0, 0.0
            );
            AdvancedLight lightA = exactTemplate(100, 0.5, 0.5, -20.5, 4.0F, 1.0F)
                    .materialize(5001L, 1L);
            AdvancedLight lightB = exactTemplate(100, 40.5, 0.5, -20.5, 8.0F, 1.0F)
                    .materialize(5002L, 1L);
            require(vis.mayReceive(lightA, view) && !vis.mayReceive(lightB, view)
                            && boxQueryCount.get() == 2,
                    "initial receiver queries did not populate cache");

            TerrainLightVisibility afterStaticBump = TerrainLightVisibility.forFrame(world, view);
            AdvancedLight republishedLightA = exactTemplate(100, 0.5, 0.5, -20.5, 4.0F, 1.0F)
                    .materialize(5001L, 2L);
            require(afterStaticBump == vis
                            && afterStaticBump.mayReceive(republishedLightA, view)
                            && !afterStaticBump.mayReceive(lightB, view)
                            && boxQueryCount.get() == 2,
                    "republishing a light with unchanged geometry lost its visibility entry");

            AdvancedLight lightARadiusChanged = exactTemplate(100, 0.5, 0.5, -20.5, 5.0F, 1.0F)
                    .materialize(5001L, 2L);
            require(afterStaticBump.mayReceive(lightARadiusChanged, view)
                            && !afterStaticBump.mayReceive(lightB, view)
                            && boxQueryCount.get() == 3,
                    "radius update failed to invalidate only the updated stableId");

            AdvancedLight lightBPosShifted = exactTemplate(100, 40.75, 0.5, -20.5, 8.0F, 1.0F)
                    .materialize(5002L, 2L);
            require(!afterStaticBump.mayReceive(lightBPosShifted, view)
                            && boxQueryCount.get() == 4,
                    "position shift at same stableId/radius reused stale receiver cache entry");

            AdvancedLight left = exactTemplate(100, -6.5, 0.5, -20.5, 4.0F, 1.0F)
                    .materialize(5003L, 1L);
            AdvancedLight right = exactTemplate(100, 6.5, 0.5, -20.5, 4.0F, 1.0F)
                    .materialize(5003L, 2L);
            require(!vis.mayReceive(left, view) && vis.mayReceive(right, view)
                            && boxQueryCount.get() == 6,
                    "a mirrored position must recheck its visibility for the same stable ID");

            // 6. Per-section bounds & enclosure memoization + registry O(1) section culling.
            TerrainLightVisibility.invalidate(owner);
            boxQueryCount.set(0);
            visibleBox[0] = 0.0;
            visibleBox[1] = 0.0;
            visibleBox[2] = -32.0;
            visibleBox[3] = 2.0;
            visibleBox[4] = 2.0;
            visibleBox[5] = -29.0;
            vis = TerrainLightVisibility.publishForTesting(
                    owner, world, cameraSection, 3, 128.0F, query, 0.0, 0.0, 0.0
            );
            long occludedSection = SectionPos.asLong(-1, 0, -2); // x=[-16..-1], z=[-32..-17] (inside 90-deg frustum)
            long visibleSection = SectionPos.asLong(0, 0, -2);   // x=[0..15], z=[-32..-17]
            AdvancedLightRegistry registry = new AdvancedLightRegistry();
            for (int i = 0; i < 4; i++) {
                registry.recordBlockChange(world, DIMENSION, occludedSection, i,
                        60_000L + i, exactTemplate(100, -12.5 + i * 0.25, 0.5, -30.5, 3.0F, 1.0F));
                registry.recordBlockChange(world, DIMENSION, visibleSection, i,
                        61_000L + i, exactTemplate(100, 0.5 + i * 0.25, 0.5, -30.5, 3.0F, 1.0F));
            }
            LightFrameSnapshot culledSnapshot = registry.snapshotForFrame(view, 4096, 4096);
            require(culledSnapshot.lights().size() == 4
                            && culledSnapshot.droppedLightCount() == 0
                            && registry.telemetry().directVisibilityCulls() == 4L
                            && stableIds(culledSnapshot.lights()).stream().allMatch(id -> id >= 61_000L),
                    "O(1) section-level mayReceiveBounds did not cull occluded section");
            // 1 bounds check for occludedSection + 1 bounds check + 4 per-light checks for visibleSection = 6.
            require(boxQueryCount.get() == 6,
                    "expected 1 bounds probe for occluded section + 1 bounds + 4 light probes for visible section, got "
                            + boxQueryCount.get());

            LightFrameSnapshot memoizedSnapshot = registry.snapshotForFrame(view, 4096, 4096);
            require(memoizedSnapshot.lights().equals(culledSnapshot.lights())
                            && boxQueryCount.get() == 6,
                    "per-section bounds/receiver caches did not memoize across same-graph frames");

            // Enclosure memoizes per Sodium graph frame, and invalidates on new treeFrame.
            require(vis.sourceSectionEnclosed(occludedSection, view)
                            && vis.sourceSectionEnclosed(occludedSection, view)
                            && boxQueryCount.get() == 7,
                    "sourceSectionEnclosed was not memoized within the Sodium graph frame");

            TerrainLightVisibility nextGraph = TerrainLightVisibility.publishForTesting(
                    owner, world, cameraSection, 4, 128.0F, query, 0.0, 0.0, 0.0
            );
            require(TerrainLightVisibility.sectionCacheSize() == 0
                            && TerrainLightVisibility.receiverCacheSize() == 0
                            && nextGraph.sourceSectionEnclosed(occludedSection, view)
                            && boxQueryCount.get() == 8,
                    "Sodium graph frame advance did not clear per-section and receiver caches");
        } finally {
            TerrainLightVisibility.invalidate(owner);
        }
    }

    private static void testBroadDistantStaticShadowGroups() {
        LightWorldToken world = new LightWorldToken(1L, DIMENSION);
        DirectLightFrustum far = directLightFrustum(Matrix4.identity());
        DenseStaticShadowGroups merger = new DenseStaticShadowGroups(32);
        List<AdvancedLight> spaced = new ArrayList<>();
        for (int x : new int[] {1, 5}) {
            for (int z : new int[] {-47, -43}) {
                addDistantColumn(spaced, x, 2, z);
            }
        }
        LightFrameSnapshot spacedFrame = new LightFrameSnapshot(1, world, 0, spaced, spaced.size(), 0, 0);
        require(merger.merge(spacedFrame).staticLightCount() == 8
                        && merger.mergeDistant(spacedFrame, far, null).staticLightCount() == 8,
                "The earlier two-origin and single-column plans cannot collapse parallel vines in one cell");
        LightFrameSnapshot parallel = merger.mergeBroadDistant(spacedFrame, far, null);
        require(parallel.staticLightCount() == 4 && merger.parallelGroups() == 1
                        && merger.widenedGroups() == 0
                        && parallel.lights().stream().allMatch(light -> light.y() == 3.5
                        && light.radius() == 12.0f && light.intensity() == 6.0f),
                "Four independently merged columns must preserve their own real shadow origins and radiance");
        require(parallel.equals(merger.mergeDistant(spacedFrame, far, null, section -> null)),
                "Production grouping must match the measured experiment without wider proxies");

        List<AdvancedLight> dense = new ArrayList<>();
        for (int x = 1; x <= 3; x++) {
            for (int z = -47; z <= -45; z++) {
                addDistantColumn(dense, x, 2, z);
            }
        }
        LightFrameSnapshot denseFrame = new LightFrameSnapshot(1, world, 0, dense, dense.size(), 0, 0);
        LightFrameSnapshot denseFine = merger.merge(denseFrame);
        require(denseFine.staticLightCount() == 2
                        && merger.mergeDistant(denseFrame, far, null, section -> null).equals(denseFine),
                "Unknown geometry keeps the fine plan when parallel columns would increase work");

        long[] occupancy = new long[VoxelSectionSnapshot.BLOCK_COUNT];
        byte[] optical = new byte[VoxelSectionSnapshot.BLOCK_COUNT];
        Arrays.fill(optical, (byte) VoxelMaterialDescriptor.defaults(VoxelMaterialClass.AIR).packedUnsignedByte());
        byte opaque = (byte) VoxelMaterialDescriptor.defaults(VoxelMaterialClass.OPAQUE).packedUnsignedByte();
        for (int z = 0; z <= 4; z++) {
            for (int x = 0; x <= 4; x++) {
                int roofIndex = (5 << 8) | (z << 4) | x;
                occupancy[roofIndex] = -1L;
                optical[roofIndex] = opaque;
            }
        }
        VoxelSectionSnapshot uniformRoof = new VoxelSectionSnapshot(occupancy, optical);
        long geometrySection = net.minecraft.core.SectionPos.asLong(0, 0, -3);
        LightFrameSnapshot wide = merger.mergeDistant(denseFrame, far, null,
                section -> section == geometrySection ? uniformRoof : null);
        require(wide.staticLightCount() == 1 && merger.widenedGroups() == 1,
                "Known clear geometry and a uniform roof permit one wider real anchor");
        require(merger.mergeBroadDistant(denseFrame, far, null).equals(denseFine) && merger.widenedGroups() == 0,
                "Production grouping must only use original emitter radii");
        AdvancedLight anchor = wide.lights().getFirst();
        require(anchor.x() == 2.5 && anchor.y() == 3.5 && anchor.z() == -45.5
                        && anchor.radius() >= 12.0 + Math.sqrt(3.0) && anchor.radius() < 14.0
                        && anchor.shadowSourceClass() == LocalShadowSourceClass.STATIC_CACHE
                        && anchor.emitsFromBlock(2, 3, -46)
                        && dense.stream().noneMatch(light -> light.stableId() == anchor.stableId())
                        && sameIntegratedLightingEnergy(wide, denseFrame),
                "A wide light must be centered on a real emitter, cover every source and conserve integrated energy");
        DirectLightFrustum transition = directLightFrustum(Matrix4.identity(), new FrameState.CameraPosition(0, 0, -8));
        LightFrameSnapshot partial = merger.mergeDistant(denseFrame, transition, null, section -> uniformRoof);
        AdvancedLight progressive = partial.lights().stream()
                .filter(light -> light.stableId() == anchor.stableId()).findFirst().orElseThrow();
        require(progressive.radius() == anchor.radius() && progressive.intensity() < anchor.intensity()
                        && partial.staticLightCount() == 3 && sameIntegratedLightingEnergy(partial, denseFrame),
                "The transition conserves flux with a constant shadow radius and distinct original sources");

        var berryState = Blocks.CAVE_VINES.defaultBlockState().setValue(CaveVines.BERRIES, true);
        var berryMaterial = VoxelMaterialDescriptor.defaults(VoxelMaterialClass.CUTOUT);
        var berryShape = VoxelShapeEncoder.encode(
                berryState.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO), VoxelSubdivision.FOUR, berryMaterial);
        byte berryOptical = (byte) VoxelMaterialDescriptor.packedUnsignedByte(
                berryMaterial.materialClass(), 1.0f - berryShape.coverageByte() / 255.0f);
        short[] shapeIds = new short[VoxelSectionSnapshot.BLOCK_COUNT];
        for (AdvancedLight light : dense) {
            int x = ((int) Math.floor(light.x())) & 15;
            int y = ((int) Math.floor(light.y())) & 15;
            int z = ((int) Math.floor(light.z())) & 15;
            int member = (y << 8) | (z << 4) | x;
            occupancy[member] = berryShape.occupancyMask();
            optical[member] = berryOptical;
            shapeIds[member] = (short) berryShape.shapeProxyId();
        }
        VoxelSectionSnapshot berries = new VoxelSectionSnapshot(occupancy, optical,
                new byte[VoxelSectionSnapshot.BLOCK_COUNT], shapeIds);
        LightFrameSnapshot berryWide = merger.mergeDistant(denseFrame, far, null, section -> berries);
        require(berryWide.staticLightCount() == 1
                        && berryWide.lights().getFirst().shadowEmitterFootprint().blocks().size() == 27
                        && !berryWide.lights().getFirst().emitsFromBlock(4, 3, -44),
                "Real berry occluders can form a wide source whose shadow footprint is exact");
        require(merger.mergeDistant(denseFrame, far, null, section -> berries)
                        .lights().getFirst().shadowEmitterFootprint()
                        == berryWide.lights().getFirst().shadowEmitterFootprint(),
                "An unchanged accepted section reuses the exact shadow footprint");

        int obstacle = (3 << 8) | (4 << 4) | 4;
        occupancy[obstacle] = -1L;
        optical[obstacle] = opaque;
        VoxelSectionSnapshot blocked = new VoxelSectionSnapshot(occupancy, optical,
                new byte[VoxelSectionSnapshot.BLOCK_COUNT], shapeIds);
        require(merger.mergeDistant(denseFrame, far, section -> true, section -> blocked).equals(denseFine),
                "Enclosure must never justify widening through an occupied guard");
        occupancy[obstacle] = berryShape.occupancyMask();
        optical[obstacle] = berryOptical;
        shapeIds[obstacle] = (short) berryShape.shapeProxyId();
        VoxelSectionSnapshot nonMember = new VoxelSectionSnapshot(occupancy, optical,
                new byte[VoxelSectionSnapshot.BLOCK_COUNT], shapeIds);
        require(merger.mergeDistant(denseFrame, far, null, section -> nonMember).equals(denseFine),
                "Matching geometry outside the emitting member cells still blocks the wide plan");
        LightFrameSnapshot overflow = new LightFrameSnapshot(1, world, 0, dense, dense.size(), 0, 1);
        require(merger.mergeDistant(overflow, far, null, section -> uniformRoof).equals(merger.merge(overflow)),
                "Incomplete source membership must leave the existing fine plan in place");
    }

    private static void testProductionDistantLightGrouping() {
        List<AdvancedLight> lights = new ArrayList<>();
        for (int x : new int[] {1, 5}) {
            for (int z : new int[] {-47, -43}) {
                addDistantColumn(lights, x, 2, z);
            }
        }
        LightWorldToken world = new LightWorldToken(1L, DIMENSION);
        LightFrameSnapshot snapshot = new LightFrameSnapshot(1, world, 0, lights, lights.size(), 0, 0);
        DirectLightFrustum far = directLightFrustum(Matrix4.identity());
        int capacity = 16;
        DenseStaticShadowGroups groups = new DenseStaticShadowGroups(capacity, false);
        LightFrameSnapshot fine = groups.merge(snapshot);
        long section = net.minecraft.core.SectionPos.asLong(0, 0, -3);
        require(groups.mergeColumns(snapshot, far, ignored -> true, DistantLightGrouping.OFF).equals(fine)
                        && groups.mergeColumns(snapshot, far, null, DistantLightGrouping.ENCLOSED).equals(fine)
                        && groups.mergeColumns(snapshot, far, key -> key != section,
                        DistantLightGrouping.ENCLOSED).equals(fine),
                "Conservative coarsening requires the current, matching enclosure proof");
        LightFrameSnapshot firstClosed = groups.mergeColumns(snapshot, far, key -> key == section,
                DistantLightGrouping.ENCLOSED);
        LightFrameSnapshot merged = firstClosed;
        for (int frame = 1; frame < 8; frame++) {
            merged = groups.mergeColumns(snapshot, far, key -> key == section, DistantLightGrouping.ENCLOSED);
        }
        require(firstClosed.staticLightCount() > merged.staticLightCount()
                        && merged.staticLightCount() == 4 && groups.enclosedGroups() == 1
                        && sameIntegratedLightingEnergy(merged, snapshot)
                        && groups.widenedGroups() == 0,
                "Enclosure eases in on real column anchors without widening or losing energy");
        require(groups.mergeColumns(snapshot, far, ignored -> false, DistantLightGrouping.ENCLOSED).equals(fine)
                        && groups.mergeColumns(snapshot, far, key -> key == section,
                        DistantLightGrouping.ENCLOSED).equals(firstClosed),
                "A newly visible section immediately restores the fine lights and clears its old ramp");
        require(groups.mergeColumns(snapshot, far, null, DistantLightGrouping.DISTANT).equals(merged)
                        && groups.enclosedGroups() == 0 && groups.widenedGroups() == 0,
                "The stronger explicit mode can group visible distant columns with their original radius");
        DirectLightFrustum close = directLightFrustum(Matrix4.identity(), new FrameState.CameraPosition(0, 0, -36));
        require(groups.mergeColumns(snapshot, close, ignored -> true, DistantLightGrouping.DISTANT).equals(fine),
                "The stronger mode preserves fine grouping close to a light's influence");
        LightFrameSnapshot dropped = new LightFrameSnapshot(1, world, 0, lights, lights.size(), 0, 1);
        require(groups.mergeColumns(dropped, far, ignored -> true, DistantLightGrouping.DISTANT)
                        .equals(groups.merge(dropped)),
                "An incomplete admission pool preserves its fine groups even in the stronger mode");
    }

    private static void addDistantColumn(final List<AdvancedLight> lights, final int x, final int y, final int z) {
        for (int offset = 0; offset < 3; offset++) {
            lights.add(new AdvancedLight(lights.size() + 1L, 1L, LightSourceKind.BLOCK,
                    x + 0.5, y + offset + 0.5, z + 0.5,
                    12.0f, 1.0f, 0.58f, 0.055f, 2.0f, 12));
        }
    }

    private static boolean sameIntegratedLightingEnergy(final LightFrameSnapshot first, final LightFrameSnapshot second) {
        double firstEnergy = first.lights().stream().mapToDouble(light -> light.intensity() * Math.pow(light.radius(), 3)).sum();
        double secondEnergy = second.lights().stream().mapToDouble(light -> light.intensity() * Math.pow(light.radius(), 3)).sum();
        return Math.abs(firstEnergy - secondEnergy) <= secondEnergy * 1e-6;
    }

    private static void testDenseBlockCompaction() {
        List<AdvancedLight> plane = new ArrayList<>();
        long stableId = 1L;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                plane.add(lavaLike(stableId++, x, 0, z));
            }
        }
        DenseBlockLightCompactor.Result compacted = DenseBlockLightCompactor.compact(
                DIMENSION,
                plane
        );
        require(compacted.rawLightCount() == 256
                        && compacted.lights().size() == 4
                        && compacted.aggregateGroupCount() == 4
                        && compacted.mergedLightCount() == 252,
                "16x1x16 lava-like plane did not compact to one proxy per 8x8 cell");
        for (AdvancedLight member : plane) {
            require(compacted.lights().stream().anyMatch(proxy -> {
                double dx = member.x() - proxy.x();
                double dy = member.y() - proxy.y();
                double dz = member.z() - proxy.z();
                return Math.sqrt(dx * dx + dy * dy + dz * dz) + member.radius()
                        <= proxy.radius() + 1.0e-5;
            }), "dense proxy radius does not contain a member influence sphere");
        }
        float sourceIntensity = plane.getFirst().intensity();
        require(compacted.lights().stream().allMatch(proxy ->
                        proxy.intensity() > sourceIntensity
                                && proxy.intensity() < sourceIntensity * 64.0F),
                "dense proxy energy scaling is outside its source-count bound");
        double expectedPlaneEnergy = plane.stream()
                .mapToDouble(AdvancedLightRegistryTests::integratedRadialEnergy)
                .sum();
        double compactedPlaneEnergy = compacted.lights().stream()
                .mapToDouble(AdvancedLightRegistryTests::integratedRadialEnergy)
                .sum();
        require(relativeError(compactedPlaneEnergy, expectedPlaneEnergy) < 1.0e-5,
                "dense proxy did not preserve integrated radial energy");

        List<AdvancedLight> threeSources = plane.subList(0, 3);
        List<AdvancedLight> fourSources = plane.subList(0, 4);
        AdvancedLight fourProxy = DenseBlockLightCompactor.compact(
                DIMENSION,
                fourSources
        ).lights().getFirst();
        require(fourProxy.shadowEmitterFootprint().blocks().equals(List.of(
                        new ShadowEmitterFootprint.Block(0, 0, 0),
                        new ShadowEmitterFootprint.Block(1, 0, 0),
                        new ShadowEmitterFootprint.Block(2, 0, 0),
                        new ShadowEmitterFootprint.Block(3, 0, 0)
                ))
                        && fourProxy.emitsFromBlock(0, 0, 0)
                        && fourProxy.emitsFromBlock(3, 0, 0)
                        && !fourProxy.emitsFromBlock(4, 0, 0),
                "dense proxy did not retain its exact shadow-emitter footprint");
        require(DenseBlockLightCompactor.compact(DIMENSION, threeSources).lights().size() == 3
                        && DenseBlockLightCompactor.compact(DIMENSION, fourSources).lights().size()
                        == 1,
                "dense representation no longer uses the intended four-source threshold");

        List<AdvancedLight> coarseThreshold = new ArrayList<>();
        for (int z = 0; z < 4; z++) {
            for (int x = 0; x < 8; x++) {
                coarseThreshold.add(lavaLike(60_000L + z * 8L + x, x, 0, z));
            }
        }
        DenseBlockLightCompactor.Result thirtyTwo = DenseBlockLightCompactor.compact(
                DIMENSION,
                coarseThreshold
        );
        DenseBlockLightCompactor.Result thirtyOne = DenseBlockLightCompactor.compact(
                DIMENSION,
                coarseThreshold.subList(0, 31)
        );
        AdvancedLight coarseExemplar = coarseThreshold.getFirst();
        long coarseStableId = StableLightIds.denseBlock(
                DIMENSION,
                0,
                0,
                0,
                8,
                coarseExemplar.radius(),
                coarseExemplar.red(),
                coarseExemplar.green(),
                coarseExemplar.blue(),
                coarseExemplar.intensity(),
                coarseExemplar.priority()
        );
        require(DenseBlockLightCompactor.denseThreshold(8) == 32
                        && thirtyTwo.lights().size() == 1
                        && thirtyTwo.aggregateGroupCount() == 1
                        && thirtyTwo.lights().getFirst().stableId() == coarseStableId
                        && thirtyTwo.lights().getFirst().shadowEmitterFootprint().blocks().size()
                        == 32
                        && thirtyOne.lights().stream().noneMatch(
                        light -> light.stableId() == coarseStableId
                ),
                "coarse dense representation no longer switches exactly at 32 sources");
        double[][] transitionProbes = {
                {1.5, -1.5, 0.5},
                {-1.0, -1.5, 0.5},
                {5.0, -1.5, 0.5},
                {1.5, -5.5, 0.5}
        };
        for (double[] probe : transitionProbes) {
            double before = threeSources.stream().mapToDouble(light -> radialContribution(
                    light, probe[0], probe[1], probe[2]
            )).sum();
            double after = radialContribution(fourProxy, probe[0], probe[1], probe[2]);
            double ratio = after / before;
            require(ratio >= 0.75 && ratio <= 1.50,
                    "dense 3-to-4 transition changed radial light by " + ratio);
        }

        List<AdvancedLight> ordinaryBlocks = List.of(
                exactBlockLight(30_001L, 0.5, 0.5, 0.5),
                exactBlockLight(30_002L, 1.5, 0.5, 0.5),
                exactBlockLight(30_003L, 2.5, 0.5, 0.5),
                exactBlockLight(30_004L, 3.5, 0.5, 0.5)
        );
        require(DenseBlockLightCompactor.compact(DIMENSION, ordinaryBlocks).lights().size()
                        == ordinaryBlocks.size(),
                "ordinary block emitters were merged as if they were a dense fluid surface");
        require(ordinaryBlocks.stream().allMatch(light ->
                        light.shadowEmitterFootprint().isEmpty()),
                "ordinary block emitters unexpectedly gained an aggregate footprint");

        List<AdvancedLight> reversed = new ArrayList<>(plane);
        Collections.reverse(reversed);
        require(compacted.equals(DenseBlockLightCompactor.compact(DIMENSION, reversed)),
                "dense compaction changed with insertion order");

        AdvancedLight negative = lavaLike(10_000L, -1, -1, -1);
        DenseBlockLightCompactor.GroupKey negativeKey =
                DenseBlockLightCompactor.groupKey(negative);
        DenseBlockLightCompactor.GroupKey negativeCoarseKey =
                DenseBlockLightCompactor.groupKey(negative, 8);
        require(negativeKey.cellX() == -4
                        && negativeKey.cellY() == -4
                        && negativeKey.cellZ() == -4
                        && negativeCoarseKey.cellX() == -8
                        && negativeCoarseKey.cellY() == -8
                        && negativeCoarseKey.cellZ() == -8,
                "dense compaction did not use floor-aligned cells at negative coordinates");

        List<AdvancedLight> mixed = new ArrayList<>(plane.subList(0, 4));
        AdvancedLight differentHue = new AdvancedLight(
                20_000L,
                1L,
                LightSourceKind.BLOCK,
                0.5,
                0.5,
                0.5,
                plane.getFirst().radius(),
                0.035F,
                0.34F,
                1.0F,
                plane.getFirst().intensity(),
                plane.getFirst().priority()
        );
        mixed.add(differentHue);
        DenseBlockLightCompactor.Result mixedResult = DenseBlockLightCompactor.compact(
                DIMENSION,
                mixed
        );
        require(mixedResult.lights().size() == 2
                        && mixedResult.aggregateGroupCount() == 1
                        && mixedResult.lights().stream().anyMatch(light ->
                        light.stableId() == differentHue.stableId()),
                "dense compaction merged different photometric signatures");

        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        Object world = new Object();
        LightSectionTask denseTask = registry.beginSectionTask(world, DIMENSION, 77L);
        LightSectionCandidate denseCandidate = StaticLightSectionScanner.scan(
                denseTask,
                0,
                0,
                0,
                AdvancedLightRegistry.MAX_LIGHTS_PER_SECTION,
                (localIndex, x, y, z) -> new LightTemplate(
                        LightSourceKind.BLOCK,
                        x + 0.5,
                        y + 0.5,
                        z + 0.5,
                        12.75F,
                        1.0F,
                        0.08F,
                        0.004F,
                        3.15F,
                        240,
                        true
                )
        );
        registry.noteStaticScan(denseCandidate);
        require(denseCandidate.emittedLightCount() == 4096
                        && denseCandidate.entries().size() == 4096
                        && denseCandidate.droppedLightCount() == 0,
                "dense section lost members before aggregation");
        require(registry.publishAccepted(denseCandidate),
                "stratified dense section was not accepted");
        LightFrameSnapshot denseSnapshot = registry.snapshotForFrame(0, 0, 0, 256);
        require(denseSnapshot.lights().size() == 8,
                "full 16^3 dense section did not compact to all eight 8^3 spatial cells");
        double fullSectionEnergy = denseSnapshot.lights().stream()
                .mapToDouble(AdvancedLightRegistryTests::integratedRadialEnergy)
                .sum();
        double oneLavaEnergy = integratedRadialEnergy(lavaLike(40_000L, 0, 0, 0));
        require(relativeError(fullSectionEnergy, oneLavaEnergy * 4096.0) < 1.0e-5,
                "full dense section lost integrated energy during compaction");
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    AdvancedLight member = lavaLike(50_000L + (y << 8 | z << 4 | x), x, y, z);
                    require(denseSnapshot.lights().stream().anyMatch(proxy -> {
                        double dx = member.x() - proxy.x();
                        double dy = member.y() - proxy.y();
                        double dz = member.z() - proxy.z();
                        return Math.sqrt(dx * dx + dy * dy + dz * dz) + member.radius()
                                <= proxy.radius() + 1.0e-5;
                    }), "full dense section proxy support lost a fluid cell");
                }
            }
        }
        require(registry.telemetry().sectionLightOverflows() == 0L,
                "represented dense cells were reported as section overflow");

        long soulStableId = 99_999L;
        registry.recordBlockChange(
                world,
                DIMENSION,
                77L,
                0,
                soulStableId,
                new LightTemplate(
                        LightSourceKind.BLOCK,
                        0.5,
                        0.5,
                        0.5,
                        9.0F,
                        0.035F,
                        0.34F,
                        1.0F,
                        1.78F,
                        160
                )
        );
        LightFrameSnapshot withSoul = registry.snapshotForFrame(0, 0, 0, 128);
        require(stableIds(withSoul.lights()).contains(soulStableId),
                "dense bright emitters still displaced a nearby lower-emission source");
        require(new HashSet<>(stableIds(withSoul.lights())).equals(new HashSet<>(stableIds(
                        registry.snapshotForFrame(200, 80, -200, 128).lights()
                ))),
                "camera motion changed the compacted source set without an admission overflow");
        registry.recordBlockChange(world, DIMENSION, 77L, 0, soulStableId, null);
        require(!stableIds(registry.snapshotForFrame(0, 0, 0, 128).lights())
                        .contains(soulStableId),
                "dense-section cache retained a removed source");
    }

    private static void testDirectLightFrustumClassification() {
        DirectLightFrustum forward = directLightFrustum(Matrix4.identity());
        AdvancedLight intersectingEdge = exactTemplate(
                1,
                11.0,
                0.0,
                -10.0,
                2.0F,
                0.01F
        ).materialize(1L, 1L);
        AdvancedLight outsideGuard = exactTemplate(
                240,
                20.0,
                0.0,
                -10.0,
                1.0F,
                10.0F
        ).materialize(2L, 1L);
        AdvancedLight guardBand = exactTemplate(
                240,
                11.5,
                0.0,
                -10.0,
                1.0F,
                10.0F
        ).materialize(6L, 1L);
        AdvancedLight behindCamera = exactTemplate(
                240,
                0.0,
                0.0,
                10.0,
                1.0F,
                10.0F
        ).materialize(3L, 1L);
        AdvancedLight cameraInside = exactTemplate(
                1,
                0.0,
                0.0,
                0.0,
                2.0F,
                0.01F
        ).materialize(4L, 1L);
        AdvancedLight crossesFarPlane = exactTemplate(
                1,
                0.0,
                0.0,
                -104.0,
                5.0F,
                0.01F
        ).materialize(5L, 1L);
        require(forward.classify(intersectingEdge) == DirectLightFrustum.Tier.INTERSECTING,
                "direct-light visibility tested the emitter point instead of its influence sphere");
        require(forward.classify(outsideGuard) == DirectLightFrustum.Tier.BACKGROUND,
                "fully off-frustum influence sphere was not classified as background");
        require(forward.classify(guardBand) == DirectLightFrustum.Tier.GUARD_BAND,
                "one-block direct-light guard band was not classified separately");
        require(forward.classify(behindCamera) == DirectLightFrustum.Tier.BACKGROUND,
                "light fully behind the camera was not classified as background");
        require(forward.classify(cameraInside) == DirectLightFrustum.Tier.INTERSECTING,
                "camera-inside influence sphere was incorrectly culled");
        require(forward.classify(crossesFarPlane) == DirectLightFrustum.Tier.INTERSECTING,
                "sphere crossing the far plane was culled by its center");

        Matrix4 degenerateView = Matrix4.of(
                0.0, 0.0, 0.0, 0.0,
                0.0, 0.0, 0.0, 0.0,
                0.0, 0.0, 0.0, 0.0,
                0.0, 0.0, 0.0, 1.0
        );
        require(directLightFrustum(degenerateView).classify(outsideGuard)
                        == DirectLightFrustum.Tier.INTERSECTING,
                "invalid view data did not fail open to a protected light");
    }

    private static void testFullCandidatePoolCameraStability() {
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        Object world = new Object();
        long dimVisibleId = AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS;
        for (int index = 0; index < AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS; index++) {
            long stableId = index + 1L;
            registry.recordBlockChange(
                    world,
                    DIMENSION,
                    index / 256,
                    index & 255,
                    stableId,
                    exactTemplate(
                            stableId == dimVisibleId ? 1 : 100,
                            0.0,
                            0.0,
                            -10.0,
                            2.5F,
                            stableId == dimVisibleId ? 0.01F : 1.0F
                    )
            );
        }
        DirectLightFrustum forward = directLightFrustum(Matrix4.identity());
        DirectLightFrustum backward = directLightFrustum(yaw180View());
        LightFrameSnapshot forwardComplete = registry.snapshotForFrame(
                forward,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
        );
        LightFrameSnapshot backwardComplete = registry.snapshotForFrame(
                backward,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
        );
        require(forwardComplete.lights().size() == AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
                        && forwardComplete.droppedLightCount() == 0
                        && backwardComplete.lights().isEmpty()
                        && backwardComplete.droppedLightCount() == 0
                        && registry.telemetry().directVisibilityCulls()
                        == AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
                        && registry.telemetry().frameLightOverflows() == 0L,
                "background-only direct frame was uploaded or reported as overflow");

        LightFrameSnapshot legacyComplete = registry.snapshotForFrame(
                0.0,
                0.0,
                0.0,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
        );
        require(legacyComplete.lights().equals(forwardComplete.lights())
                        && legacyComplete.droppedLightCount() == 0,
                "direct visibility filtering leaked into the camera-independent snapshot API");

        long brightBehindId = dimVisibleId + 1L;
        registry.recordBlockChange(
                world,
                DIMENSION,
                16L,
                0,
                brightBehindId,
                exactTemplate(240, 0.0, 0.0, 10.0, 2.5F, 10.0F)
        );
        LightFrameSnapshot forwardOverflow = registry.snapshotForFrame(
                forward,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
        );
        require(forwardOverflow.droppedLightCount() == 0
                        && stableIds(forwardOverflow.lights()).contains(dimVisibleId)
                        && !stableIds(forwardOverflow.lights()).contains(brightBehindId)
                        && registry.telemetry().directVisibilityCulls()
                        == AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS + 1L
                        && registry.telemetry().frameLightOverflows() == 0L
                        && registry.telemetry().protectedFrameLightOverflows() == 0L,
                "bright background light displaced a dim visible influence sphere");

        LightFrameSnapshot backwardOverflow = registry.snapshotForFrame(
                backward,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
        );
        require(backwardOverflow.lights().size() == 1
                        && backwardOverflow.droppedLightCount() == 0
                        && stableIds(backwardOverflow.lights()).contains(brightBehindId)
                        && !stableIds(backwardOverflow.lights()).contains(dimVisibleId)
                        && registry.telemetry().directVisibilityCulls()
                        == 2L * AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS + 1L
                        && registry.telemetry().frameLightOverflows() == 0L
                        && registry.telemetry().protectedFrameLightOverflows() == 0L,
                "camera rotation did not refresh direct-light visibility admission");

        registry.recordBlockChange(
                world,
                DIMENSION,
                16L,
                1,
                brightBehindId + 1L,
                exactTemplate(240, 0.0, 0.0, -10.0, 2.5F, 10.0F)
        );
        LightFrameSnapshot protectedOverflow = registry.snapshotForFrame(
                forward,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
        );
        require(protectedOverflow.lights().size()
                        == AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
                        && protectedOverflow.droppedLightCount() == 1
                        && registry.telemetry().frameLightOverflows() == 1L
                        && registry.telemetry().protectedFrameLightOverflows() == 1L,
                "overflow of more than 4096 potentially visible influence spheres was hidden");
    }

    private static void testVisibleOverflowPrefersNearestMembership() {
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        Object world = new Object();
        int capacity = AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS;
        long farthestStableId = 1L;
        long nearestStableId = capacity + 1L;
        for (int index = 0; index <= capacity; index++) {
            long stableId = index + 1L;
            double z = stableId == farthestStableId
                    ? -90.0
                    : stableId == nearestStableId ? -2.0 : -10.0;
            registry.recordBlockChange(
                    world,
                    DIMENSION,
                    index / 256,
                    index & 255,
                    stableId,
                    exactTemplate(100, 0.0, 0.0, z, 1.0F, 1.0F)
            );
        }

        DirectLightFrustum forward = directLightFrustum(Matrix4.identity());
        LightFrameSnapshot direct = registry.snapshotForFrame(forward, capacity, capacity);
        require(direct.lights().size() == capacity
                        && direct.droppedLightCount() == 1
                        && stableIds(direct.lights()).contains(nearestStableId)
                        && !stableIds(direct.lights()).contains(farthestStableId)
                        && direct.lights().getFirst().stableId() == nearestStableId,
                "visible full-pool overload preferred stableId over camera relevance");
        List<AdvancedLight> expectedUploadOrder = new ArrayList<>(direct.lights());
        expectedUploadOrder.sort(FrameLightOrder.directComparator(0.0, 0.0, 0.0));
        require(direct.lights().equals(expectedUploadOrder),
                "direct GPU upload did not preserve camera-relative membership order");

        LightFrameSnapshot legacy = registry.snapshotForFrame(
                0.0,
                0.0,
                0.0,
                capacity,
                capacity
        );
        require(stableIds(legacy.lights()).contains(farthestStableId)
                        && !stableIds(legacy.lights()).contains(nearestStableId),
                "direct camera-relative admission leaked into the legacy full-pool API");
    }

    private static void testDirectUploadProtectsCloseLightBeforeClusterCap() {
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        Object world = new Object();
        int clusterCap = AdvancedLightingLayout.MAX_LIGHTS_PER_CLUSTER;
        long closeStableId = clusterCap + 1L;
        for (int index = 0; index < clusterCap; index++) {
            long stableId = index + 1L;
            registry.recordBlockChange(
                    world,
                    DIMENSION,
                    index / 256,
                    index & 255,
                    stableId,
                    exactTemplate(240, 0.0, 0.0, -8.0, 12.0F, 10.0F)
            );
        }
        registry.recordBlockChange(
                world,
                DIMENSION,
                2L,
                1,
                closeStableId,
                exactTemplate(1, 0.0, 0.0, -1.0, 2.0F, 0.01F)
        );

        LightFrameSnapshot direct = registry.snapshotForFrame(
                directLightFrustum(Matrix4.identity()),
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
        );
        require(direct.lights().size() == clusterCap + 1
                        && direct.lights().getFirst().stableId() == closeStableId,
                "dense high-energy lights displaced a close visible light past the cluster cap");
        List<AdvancedLight> expectedDirectOrder = new ArrayList<>(direct.lights());
        expectedDirectOrder.sort(FrameLightOrder.directComparator(0.0, 0.0, 0.0));
        require(direct.lights().equals(expectedDirectOrder),
                "direct upload is not deterministically ordered by camera relevance");

        LightFrameSnapshot legacy = registry.snapshotForFrame(
                0.0,
                0.0,
                0.0,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
        );
        require(legacy.lights().getFirst().stableId() != closeStableId,
                "direct cluster-overflow order leaked into the legacy snapshot API");
    }

    private static void testDirectFrameCompactsBackgroundGpuWork() {
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        Object world = new Object();
        LightWorldToken token = registry.openWorld(world, DIMENSION);
        int staticBackgroundCount = AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS - 1;
        for (int index = 0; index < staticBackgroundCount; index++) {
            registry.recordBlockChange(
                    world,
                    DIMENSION,
                    index / 256,
                    index & 255,
                    index + 1L,
                    exactTemplate(240, 0.0, 0.0, 10.0, 1.0F, 10.0F)
            );
        }

        List<Long> eligibleIds = new ArrayList<>();
        for (int index = 0; index < 9; index++) {
            long stableId = 10_000L + index;
            eligibleIds.add(stableId);
            registry.recordBlockChange(
                    world,
                    DIMENSION,
                    16L,
                    index,
                    stableId,
                    exactTemplate(1, index - 4.0, 0.0, -10.0, 0.5F, 0.01F)
            );
        }
        long staticGuardId = 10_009L;
        eligibleIds.add(staticGuardId);
        registry.recordBlockChange(
                world,
                DIMENSION,
                16L,
                9,
                staticGuardId,
                exactTemplate(1, 11.5, 0.0, -10.0, 1.0F, 0.01F)
        );

        AdvancedLight dynamicVisible = new AdvancedLight(
                20_000L,
                token.generation(),
                LightSourceKind.ENTITY,
                0.0,
                0.0,
                -10.0,
                0.5F,
                1.0F,
                0.25F,
                0.05F,
                0.01F,
                1
        );
        AdvancedLight dynamicGuard = new AdvancedLight(
                20_001L,
                token.generation(),
                LightSourceKind.ENTITY,
                -11.5,
                0.0,
                -10.0,
                1.0F,
                1.0F,
                0.25F,
                0.05F,
                0.01F,
                1
        );
        AdvancedLight dynamicBackground = new AdvancedLight(
                20_002L,
                token.generation(),
                LightSourceKind.ENTITY,
                0.0,
                0.0,
                10.0,
                1.0F,
                1.0F,
                0.25F,
                0.05F,
                10.0F,
                240
        );
        eligibleIds.add(dynamicVisible.stableId());
        eligibleIds.add(dynamicGuard.stableId());
        registry.publishDynamicFrame(
                token,
                List.of(dynamicVisible, dynamicGuard, dynamicBackground),
                3
        );

        DirectLightFrustum forward = directLightFrustum(Matrix4.identity());
        require(forward.classify(dynamicVisible) == DirectLightFrustum.Tier.INTERSECTING
                        && forward.classify(dynamicGuard) == DirectLightFrustum.Tier.GUARD_BAND
                        && forward.classify(dynamicBackground) == DirectLightFrustum.Tier.BACKGROUND,
                "mixed direct-light compaction fixture has invalid frustum tiers");
        LightFrameSnapshot compact = registry.snapshotForFrame(
                forward,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
        );
        require(compact.lights().size() == 12
                        && compact.staticLightCount() == 10
                        && compact.dynamicLightCount() == 2
                        && compact.droppedLightCount() == 0
                        && new HashSet<>(stableIds(compact.lights()))
                        .equals(new HashSet<>(eligibleIds))
                        && compact.lights().stream().noneMatch(
                                light -> forward.classify(light)
                                == DirectLightFrustum.Tier.BACKGROUND
                        )
                        && registry.telemetry().directVisibilityCulls()
                        == AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
                        && registry.telemetry().frameLightOverflows() == 0L,
                "direct frame did not compact static and dynamic background GPU work");

        List<Long> firstUploadOrder = stableIds(compact.lights());
        LightFrameSnapshot backward = registry.snapshotForFrame(
                directLightFrustum(yaw180View()),
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
        );
        LightFrameSnapshot forwardAgain = registry.snapshotForFrame(
                forward,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
        );
        require(backward.lights().size() == AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
                        && backward.staticLightCount() == staticBackgroundCount
                        && backward.dynamicLightCount() == 1
                        && firstUploadOrder.equals(stableIds(forwardAgain.lights())),
                "camera turn did not restore compacted registry candidates and upload order");

        long cullsBeforeLegacySnapshot = registry.telemetry().directVisibilityCulls();
        LightFrameSnapshot legacy = registry.snapshotForFrame(
                0.0,
                0.0,
                0.0,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS,
                AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
        );
        require(legacy.lights().size() == AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS
                        && legacy.droppedLightCount() == 12
                        && registry.telemetry().directVisibilityCulls()
                        == cullsBeforeLegacySnapshot,
                "legacy snapshot API unexpectedly applied direct visibility compaction");
    }

    private static void testExactStaticScanAndSectionCap() {
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        Object world = new Object();
        LightSectionTask task = registry.beginSectionTask(world, DIMENSION, 7L);
        boolean[] visited = new boolean[StaticLightSectionScanner.BLOCKS_PER_SECTION];
        AtomicInteger calls = new AtomicInteger();
        LightSectionCandidate candidate = StaticLightSectionScanner.scan(
                task,
                32,
                -16,
                48,
                AdvancedLightRegistry.MAX_LIGHTS_PER_SECTION,
                (localIndex, x, y, z) -> {
                    require(!visited[localIndex], "static scanner revisited local index " + localIndex);
                    visited[localIndex] = true;
                    calls.incrementAndGet();
                    return template(100 + (localIndex & 7), x, y, z);
                }
        );
        registry.noteStaticScan(candidate);
        require(calls.get() == 4096 && candidate.scannedStateCount() == 4096,
                "full section was not scanned exactly once");
        require(candidate.emittedLightCount() == 4096
                        && candidate.entries().size() == AdvancedLightRegistry.MAX_LIGHTS_PER_SECTION
                        && candidate.droppedLightCount() == 0,
                "static section cap/overflow mismatch");
        require(registry.publishAccepted(candidate), "exact static candidate was not accepted");
        LightFrameSnapshot snapshot = registry.snapshotForFrame(0.0, 0.0, 0.0, 4096);
        require(snapshot.staticLightCount() == AdvancedLightRegistry.MAX_LIGHTS_PER_SECTION,
                "accepted static section lost retained lights");
        LightRegistryTelemetry telemetry = registry.telemetry();
        require(telemetry.staticSectionsScanned() == 1L
                        && telemetry.staticStatesScanned() == 4096L
                        && telemetry.sectionLightOverflows() == 0L,
                "static scan telemetry mismatch: " + telemetry);
    }

    private static void testOverrideRacePermutations() {
        Random random = new Random(0x4c334c49474854L);
        for (int iteration = 0; iteration < 512; iteration++) {
            int iterationId = iteration;
            int localIndex = random.nextInt(4096);
            int priority = 1 + random.nextInt(500);
            boolean replacementPresent = random.nextBoolean();
            for (boolean overrideBeforePublish : new boolean[]{false, true}) {
                AdvancedLightRegistry registry = new AdvancedLightRegistry();
                Object world = new Object();
                long sectionKey = 1000L + iteration;
                LightSectionTask task = registry.beginSectionTask(world, DIMENSION, sectionKey);
                LightSectionCandidate base = candidate(
                        task,
                        Map.of(localIndex, template(priority - 1, localIndex, 0, 0))
                );
                Runnable override = () -> registry.recordBlockChange(
                        world,
                        DIMENSION,
                        sectionKey,
                        localIndex,
                        StableLightIds.block(DIMENSION, iterationId, localIndex, 3),
                        replacementPresent ? template(priority, iterationId, localIndex, 3) : null
                );
                if (overrideBeforePublish) {
                    override.run();
                }
                require(registry.publishAccepted(base), "race base candidate was rejected");
                if (!overrideBeforePublish) {
                    override.run();
                }
                LightFrameSnapshot snapshot = registry.snapshotForFrame(0.0, 0.0, 0.0, 16);
                require(snapshot.lights().size() == (replacementPresent ? 1 : 0),
                        "post-task override was lost in permutation " + overrideBeforePublish);
                if (replacementPresent) {
                    require(snapshot.lights().getFirst().priority() == priority,
                            "base snapshot overwrote a newer block override");
                }
            }
        }

        // Overrides at or before baseEpoch are already represented by the cloned base and expire.
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        Object world = new Object();
        registry.recordBlockChange(world, DIMENSION, 5L, 2, 50L, template(50, 0, 0, 0));
        LightSectionTask task = registry.beginSectionTask(world, DIMENSION, 5L);
        require(registry.publishAccepted(candidate(task, Map.of(2, template(60, 0, 0, 0)))),
                "post-override base was rejected");
        require(registry.snapshotForFrame(0, 0, 0, 8).lights().getFirst().priority() == 60,
                "an override already incorporated by the clone survived publication");
    }

    private static void testReplacementAndStaleDeleteOwnership() {
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        Object world = new Object();
        long sectionKey = 77L;
        LightSectionTask oldTask = registry.beginSectionTask(world, DIMENSION, sectionKey);
        LightSectionTask replacementTask = registry.beginSectionTask(world, DIMENSION, sectionKey);
        LightSectionCandidate oldCandidate = candidate(oldTask, Map.of(1, template(10, 0, 0, 0)));
        LightSectionCandidate replacement = candidate(
                replacementTask,
                Map.of(1, template(99, 0, 0, 0))
        );
        require(registry.publishAccepted(replacement), "replacement was not accepted");
        require(!registry.publishAccepted(oldCandidate), "older owner replaced a newer accepted output");
        require(registry.snapshotForFrame(0, 0, 0, 8).lights().getFirst().priority() == 99,
                "stale publication changed resident state");

        require(!registry.removeSectionIfOwner(world, sectionKey, oldTask.ownerToken()),
                "old RenderSection owner deleted its replacement");
        require(registry.snapshotForFrame(0, 0, 0, 8).lights().size() == 1,
                "stale delete removed replacement lights");
        var physicalEpoch = registry.staticSourceStateForGi(DIMENSION);
        LightSectionTask rebuiltTask = registry.beginSectionTask(world, DIMENSION, sectionKey);
        require(registry.publishAccepted(candidate(rebuiltTask, Map.of(1, template(99, 0, 0, 0)))),
                "identical mesh rebuild was not accepted");
        require(registry.snapshotForFrame(0, 0, 0, 8).lights().getFirst().generation()
                        == rebuiltTask.baseEpoch()
                        && physicalEpoch.equals(registry.staticSourceStateForGi(DIMENSION)),
                "rebuild must refresh the source generation while keeping the physical light epoch");
        require(registry.removeSectionIfOwner(world, sectionKey, rebuiltTask.ownerToken()),
                "current owner could not remove its section");
        require(registry.snapshotForFrame(0, 0, 0, 8).lights().isEmpty(),
                "owned section delete left resident lights");

        require(!replacement.discard(), "published candidate could be discarded twice");
        require(!oldCandidate.discard(), "claimed stale candidate could be discarded twice");
    }

    private static void testWorldReloadAndUnloadLifecycle() {
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        Object oldWorld = new Object();
        LightSectionTask stale = registry.beginSectionTask(oldWorld, DIMENSION, 1L);
        LightSectionCandidate staleCandidate = candidate(stale, Map.of(0, template(1, 0, 0, 0)));
        LightWorldToken beforeReload = stale.world();
        LightWorldToken afterReload = registry.reloadWorld(oldWorld, DIMENSION);
        require(!beforeReload.equals(afterReload), "resource reload did not rotate world token");
        require(!registry.publishAccepted(staleCandidate), "pre-reload worker output was accepted");

        registry.recordBlockChange(oldWorld, DIMENSION, 2L, 3, 3L, template(3, 0, 0, 0));
        require(registry.removeSectionIfOwner(oldWorld, 2L, 0L),
                "override-only section did not use the zero lifecycle owner");

        Object replacementWorld = new Object();
        LightWorldToken replacement = registry.openWorld(replacementWorld, DIMENSION);
        registry.closeWorld(oldWorld);
        require(registry.beginSectionTask(replacementWorld, DIMENSION, 9L).world().equals(replacement),
                "stale old-world close closed the replacement instance");
        registry.closeWorld(replacementWorld);
        require(registry.snapshotForFrame(0, 0, 0, 8).lights().isEmpty(),
                "world close retained a snapshot");
    }

    private static void testLifecycleOwnerSurvivesWorldTokenRotationPermutations() {
        for (boolean resourceReload : new boolean[]{false, true}) {
            AdvancedLightRegistry registry = new AdvancedLightRegistry();
            Object world = new Object();
            long sectionKey = 29L;
            LightSectionTask oldTask = registry.beginSectionTask(world, DIMENSION, sectionKey);
            require(registry.publishAccepted(candidate(
                    oldTask,
                    Map.of(1, template(1, 0, 0, 0))
            )), "pre-rotation owner was not published");

            LightWorldToken rotated;
            if (resourceReload) {
                rotated = registry.reloadWorld(world, DIMENSION);
            } else {
                registry.clear();
                rotated = registry.openWorld(world, DIMENSION);
            }
            require(!rotated.equals(oldTask.world()),
                    "world lifecycle did not rotate the registry token");
            registry.recordBlockChange(
                    world,
                    DIMENSION,
                    sectionKey,
                    2,
                    2L,
                    template(2, 0, 0, 0)
            );
            require(registry.currentOwnerToken(rotated, sectionKey) == oldTask.ownerToken(),
                    "post-rotation override lost its live RenderSection owner");
            require(!registry.removeSectionIfOwner(world, sectionKey, 0L),
                    "zero owner deleted a section still owned by the live RenderSection");
            require(registry.removeSectionIfOwner(world, sectionKey, oldTask.ownerToken()),
                    "live RenderSection owner could not unload its post-rotation override");
            require(registry.snapshotForFrame(0, 0, 0, 8).lights().isEmpty()
                            && registry.telemetry().residentSections() == 0,
                    "post-rotation section unload left an override-only ghost");
        }
    }

    private static void testLifecycleSafeCapacityOverflow() {
        AdvancedLightRegistry registry = new AdvancedLightRegistry(2);
        Object world = new Object();
        LightSectionTask first = registry.beginSectionTask(world, DIMENSION, 1L);
        LightSectionTask second = registry.beginSectionTask(world, DIMENSION, 2L);
        LightSectionTask overflow = registry.beginSectionTask(world, DIMENSION, 3L);
        require(registry.publishAccepted(candidate(first, Map.of(0, template(1, 0, 0, 0)))),
                "first bounded section was rejected");
        require(registry.publishAccepted(candidate(second, Map.of(0, template(2, 16, 0, 0)))),
                "second bounded section was rejected");
        require(!registry.publishAccepted(candidate(overflow, Map.of(0, template(3, 32, 0, 0)))),
                "capacity overflow displaced a live section");

        registry.recordBlockChange(world, DIMENSION, 1L, 0, 91L,
                template(9, 0, 0, 0));
        require(registry.removeSectionIfOwner(world, 1L, first.ownerToken()),
                "live section lost its lifecycle owner after capacity overflow");
        require(registry.removeSectionIfOwner(world, 2L, second.ownerToken()),
                "second live section could not unload after capacity overflow");
        require(registry.snapshotForFrame(0, 0, 0, 8).lights().isEmpty(),
                "capacity overflow or unload left a ghost light");
        require(registry.telemetry().residentSectionCapacityDrops() == 1L,
                "bounded registry did not report its deterministic capacity drop");

        LightSectionTask empty = registry.beginSectionTask(world, DIMENSION, 4L);
        require(registry.publishAccepted(candidate(empty, Map.of()))
                        && registry.currentOwnerToken(empty.world(), 4L) == 0L,
                "empty section consumed resident capacity or retained an owner");
    }

    private static void testDeterministicOrderingAndFrameCap() {
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        Object world = new Object();
        List<Long> ids = new ArrayList<>();
        for (long id = 1L; id <= 64L; id++) {
            ids.add(id);
        }
        ids.add(-1L);
        Collections.shuffle(ids, new Random(33L));
        for (int index = 0; index < ids.size(); index++) {
            long id = ids.get(index);
            registry.recordBlockChange(
                    world,
                    DIMENSION,
                    index / 16,
                    index & 15,
                    id,
                    template(index % 4, index, 0, 0)
            );
        }
        LightFrameSnapshot first = registry.snapshotForFrame(100, 200, 300, 17);
        LightFrameSnapshot second = registry.snapshotForFrame(100, 200, 300, 17);
        require(first.lights().equals(second.lights()),
                "same camera produced a different deterministic overflow order");
        require(first.lights().size() == 17 && first.droppedLightCount() == ids.size() - 17,
                "frame top-K cap/dropped count mismatch");
        for (int index = 1; index < first.lights().size(); index++) {
            require(FrameLightOrder.comparator(100, 200, 300).compare(
                    first.lights().get(index - 1),
                    first.lights().get(index)
            ) <= 0, "frame snapshot order is not deterministic");
        }
        List<AdvancedLight> shuffled = new ArrayList<>(first.lights());
        Collections.shuffle(shuffled, new Random(94L));
        shuffled.sort(FrameLightOrder.comparator(100, 200, 300));
        require(shuffled.equals(first.lights()), "published order is not canonical");

        AdvancedLightRegistry nearFar = new AdvancedLightRegistry();
        Object nearFarWorld = new Object();
        nearFar.recordBlockChange(
                nearFarWorld,
                DIMENSION,
                1L,
                1,
                1L,
                template(10, 1000, 0, 0)
        );
        nearFar.recordBlockChange(
                nearFarWorld,
                DIMENSION,
                2L,
                2,
                999L,
                template(10, 2, 0, 0)
        );
        require(nearFar.snapshotForFrame(0, 0, 0, 1).lights().getFirst().stableId() == 999L,
                "stable-id tie-break incorrectly kept a far light over a near light");

        AdvancedLightRegistry permuted = new AdvancedLightRegistry();
        Object permutedWorld = new Object();
        List<Long> reverse = new ArrayList<>(ids);
        Collections.reverse(reverse);
        for (int index = 0; index < reverse.size(); index++) {
            long id = reverse.get(index);
            int originalIndex = ids.indexOf(id);
            permuted.recordBlockChange(
                    permutedWorld,
                    DIMENSION,
                    originalIndex / 16,
                    originalIndex & 15,
                    id,
                    template(originalIndex % 4, originalIndex, 0, 0)
            );
        }
        require(stableIds(first.lights()).equals(stableIds(
                        permuted.snapshotForFrame(100, 200, 300, 17).lights()
                )),
                "insertion permutation changed the camera-relative top-K result");

        List<Long> firstIds = stableIds(first.lights());
        require(registry.snapshotForFrame(0, 0, 0, ids.size()).lights().size() == ids.size(),
                "larger frame after top-K cap lost an admission slot");
        require(registry.snapshotForFrame(0, 0, 0, 0).lights().isEmpty(),
                "zero-cap frame retained a candidate from a previous frame");
        require(stableIds(first.lights()).equals(firstIds),
                "reusing selection scratch mutated a published frame");

        AdvancedLight narrowNear = new AdvancedLight(
                700L,
                1L,
                LightSourceKind.BLOCK,
                5.0,
                0.0,
                0.0,
                2.0F,
                1.0F,
                1.0F,
                1.0F,
                8.0F,
                20
        );
        AdvancedLight wideFar = new AdvancedLight(
                701L,
                1L,
                LightSourceKind.BLOCK,
                6.0,
                0.0,
                0.0,
                4.0F,
                1.0F,
                1.0F,
                1.0F,
                2.0F,
                20
        );
        require(FrameLightOrder.significance(narrowNear)
                        == FrameLightOrder.significance(wideFar)
                        && FrameLightOrder.comparator(0.0, 0.0, 0.0).compare(
                        wideFar,
                        narrowNear
                ) < 0,
                "frame relevance ignored the nearer edge of a larger influence volume");

        AdvancedLight minorMaterialGain = new AdvancedLight(
                702L,
                1L,
                LightSourceKind.BLOCK,
                5.0,
                0.0,
                0.0,
                2.0F,
                1.0F,
                1.0F,
                1.0F,
                8.8F,
                20
        );
        AdvancedLight majorMaterialGain = new AdvancedLight(
                703L,
                1L,
                LightSourceKind.BLOCK,
                5.0,
                0.0,
                0.0,
                2.0F,
                1.0F,
                1.0F,
                1.0F,
                10.0F,
                20
        );
        require(!FrameLightOrder.materiallyOutranks(
                        minorMaterialGain,
                        narrowNear,
                        0.0,
                        0.0,
                        0.0
                ) && FrameLightOrder.materiallyOutranks(
                        majorMaterialGain,
                        narrowNear,
                        0.0,
                        0.0,
                        0.0
                ),
                "material replacement margin does not reject noise and admit a material gain");
    }

    private static void testRetainedAdmissionEpsilonAndInsertionPermutations() {
        final double epsilon = 0.001;
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        Object world = new Object();
        addAdmissionBoundaryLights(registry, world, DIMENSION, false);

        LightFrameSnapshot seeded = registry.snapshotForFrame(-epsilon, 0.0, 0.0, 3, 2);
        require(stableIds(seeded.lights().subList(0, 2)).equals(List.of(100L, 300L)),
                "retained admission seed did not select the camera-relative boundary pair");
        LightFrameSnapshot epsilonMotion = registry.snapshotForFrame(
                epsilon,
                0.0,
                0.0,
                3,
                2
        );
        require(stableIds(epsilonMotion.lights().subList(0, 2)).equals(
                        stableIds(seeded.lights().subList(0, 2))),
                "epsilon camera motion changed the retained admission set or order");
        List<AdvancedLight> canonicalPrefix = new ArrayList<>(
                epsilonMotion.lights().subList(0, 2)
        );
        canonicalPrefix.sort(FrameLightOrder.admissionComparator());
        require(canonicalPrefix.equals(epsilonMotion.lights().subList(0, 2)),
                "retained prefix is not camera-independent priority/significance/stable-id order");

        AdvancedLightRegistry freshAtOppositeEpsilon = new AdvancedLightRegistry();
        Object freshWorld = new Object();
        addAdmissionBoundaryLights(
                freshAtOppositeEpsilon,
                freshWorld,
                DIMENSION,
                false
        );
        require(stableIds(freshAtOppositeEpsilon.snapshotForFrame(
                epsilon,
                0.0,
                0.0,
                3,
                2
        ).lights().subList(0, 2)).equals(List.of(200L, 300L)),
                "epsilon fixture does not cross a raw camera-relative admission boundary");

        AdvancedLightRegistry permuted = new AdvancedLightRegistry();
        Object permutedWorld = new Object();
        addAdmissionBoundaryLights(permuted, permutedWorld, DIMENSION, true);
        LightFrameSnapshot permutedSeed = permuted.snapshotForFrame(
                -epsilon,
                0.0,
                0.0,
                3,
                2
        );
        require(stableIds(permutedSeed.lights().subList(0, 2)).equals(
                        stableIds(seeded.lights().subList(0, 2))),
                "retained admission seed changed under insertion permutation");
        require(stableIds(permuted.snapshotForFrame(
                epsilon,
                0.0,
                0.0,
                3,
                2
        ).lights().subList(0, 2)).equals(stableIds(seeded.lights().subList(0, 2))),
                "retained epsilon result changed under insertion permutation");

        LightFrameSnapshot materialMove = registry.snapshotForFrame(10.0, 0.0, 0.0, 3, 2);
        require(stableIds(materialMove.lights().subList(0, 2)).equals(List.of(200L, 300L)),
                "material influence-distance improvement did not replace a retained light");
    }

    private static void testRetainedAdmissionResetBoundaries() {
        final double epsilon = 0.001;

        AdvancedLightRegistry cameraCut = new AdvancedLightRegistry();
        Object cutWorld = new Object();
        addAdmissionBoundaryLights(cameraCut, cutWorld, DIMENSION, false);
        require(cameraCut.snapshotForFrame(-epsilon, 0.0, 0.0, 3, 1)
                        .lights().getFirst().stableId() == 100L,
                "camera-cut fixture did not seed the left light");
        double cutCameraX = AdvancedLightRegistry.RETAINED_ADMISSION_CAMERA_CUT_DISTANCE + 10.0;
        require(cameraCut.snapshotForFrame(cutCameraX, 0.0, 0.0, 3, 1)
                        .lights().getFirst().stableId() == 200L,
                "large camera cut did not reset retained admission");

        AdvancedLightRegistry limitChange = new AdvancedLightRegistry();
        Object limitWorld = new Object();
        addAdmissionBoundaryLights(limitChange, limitWorld, DIMENSION, false);
        require(limitChange.snapshotForFrame(-epsilon, 0.0, 0.0, 3, 1)
                        .lights().getFirst().stableId() == 100L,
                "preset-limit fixture did not seed the left light");
        require(stableIds(limitChange.snapshotForFrame(
                epsilon,
                0.0,
                0.0,
                3,
                2
        ).lights().subList(0, 2)).equals(List.of(200L, 300L)),
                "admission-limit change did not reset retained selection");

        AdvancedLightRegistry reload = new AdvancedLightRegistry();
        Object reloadWorld = new Object();
        addAdmissionBoundaryLights(reload, reloadWorld, DIMENSION, false);
        require(reload.snapshotForFrame(-epsilon, 0.0, 0.0, 3, 1)
                        .lights().getFirst().stableId() == 100L,
                "reload fixture did not seed the left light");
        reload.reloadWorld(reloadWorld, DIMENSION);
        addAdmissionBoundaryLights(reload, reloadWorld, DIMENSION, false);
        require(reload.snapshotForFrame(epsilon, 0.0, 0.0, 3, 1)
                        .lights().getFirst().stableId() == 200L,
                "resource reload retained the previous admission selection");

        AdvancedLightRegistry dimension = new AdvancedLightRegistry();
        Object dimensionWorld = new Object();
        addAdmissionBoundaryLights(dimension, dimensionWorld, DIMENSION, false);
        require(dimension.snapshotForFrame(-epsilon, 0.0, 0.0, 3, 1)
                        .lights().getFirst().stableId() == 100L,
                "dimension fixture did not seed the left light");
        String nether = "minecraft:the_nether";
        addAdmissionBoundaryLights(dimension, dimensionWorld, nether, false);
        require(dimension.snapshotForFrame(epsilon, 0.0, 0.0, 3, 1)
                        .lights().getFirst().stableId() == 200L,
                "dimension transition retained the previous admission selection");

        AdvancedLightRegistry worldChange = new AdvancedLightRegistry();
        Object firstWorld = new Object();
        addAdmissionBoundaryLights(worldChange, firstWorld, DIMENSION, false);
        require(worldChange.snapshotForFrame(-epsilon, 0.0, 0.0, 3, 1)
                        .lights().getFirst().stableId() == 100L,
                "world fixture did not seed the left light");
        Object secondWorld = new Object();
        addAdmissionBoundaryLights(worldChange, secondWorld, DIMENSION, false);
        require(worldChange.snapshotForFrame(epsilon, 0.0, 0.0, 3, 1)
                        .lights().getFirst().stableId() == 200L,
                "world transition retained the previous admission selection");

        AdvancedLightRegistry failed = new AdvancedLightRegistry();
        Object failedWorld = new Object();
        addAdmissionBoundaryLights(failed, failedWorld, DIMENSION, false);
        require(failed.snapshotForFrame(-epsilon, 0.0, 0.0, 3, 1)
                        .lights().getFirst().stableId() == 100L,
                "fail-closed fixture did not seed the left light");
        failed.failClosed("retained admission reset test", null);
        require(failed.snapshotForFrameIfHealthy(epsilon, 0.0, 0.0, 3, 1) == null,
                "failed registry returned a retained snapshot");
        failed.resetAdmissionHealth();
        addAdmissionBoundaryLights(failed, failedWorld, DIMENSION, false);
        require(failed.snapshotForFrame(epsilon, 0.0, 0.0, 3, 1)
                        .lights().getFirst().stableId() == 200L,
                "fail-closed recovery retained the previous admission selection");
    }

    private static void testDynamicCollectorBoundAndOrdering() {
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        Object world = new Object();
        LightWorldToken token = registry.openWorld(world, DIMENSION);
        BoundedDynamicLightCollector collector = new BoundedDynamicLightCollector(
                token,
                AdvancedLightRegistry.MAX_DYNAMIC_LIGHTS
        );
        List<Integer> order = new ArrayList<>();
        for (int index = 0; index < 2048; index++) {
            order.add(index);
        }
        Collections.shuffle(order, new Random(991L));
        for (int index : order) {
            collector.offer(new AdvancedLight(
                    index + 1L,
                    token.generation(),
                    LightSourceKind.ENTITY,
                    index,
                    0,
                    0,
                    4.0F,
                    1.0F,
                    0.5F,
                    0.25F,
                    1.0F,
                    index % 11
            ));
        }
        List<AdvancedLight> retained = collector.finish();
        require(retained.size() == AdvancedLightRegistry.MAX_DYNAMIC_LIGHTS
                        && collector.dropped() == 2048 - AdvancedLightRegistry.MAX_DYNAMIC_LIGHTS,
                "dynamic collector exceeded its bound");

        BoundedDynamicLightCollector reverseCollector = new BoundedDynamicLightCollector(
                token,
                AdvancedLightRegistry.MAX_DYNAMIC_LIGHTS
        );
        List<Integer> reverse = new ArrayList<>(order);
        Collections.reverse(reverse);
        for (int index : reverse) {
            reverseCollector.offer(new AdvancedLight(
                    index + 1L,
                    token.generation(),
                    LightSourceKind.ENTITY,
                    index,
                    0,
                    0,
                    4.0F,
                    1.0F,
                    0.5F,
                    0.25F,
                    1.0F,
                    index % 11
            ));
        }
        require(retained.equals(reverseCollector.finish()),
                "dynamic overflow changed with insertion order");

        BoundedDynamicLightCollector visibilityCollector = new BoundedDynamicLightCollector(
                token,
                2,
                light -> light.x() < 0.0
        );
        visibilityCollector.offer(entityLight(token, 30_001L, -1.0, 1, 0.01F));
        visibilityCollector.offer(entityLight(token, 30_002L, -2.0, 2, 1.0F));
        visibilityCollector.offer(entityLight(token, 30_003L, 1.0, 240, 10.0F));
        require(stableIds(visibilityCollector.finish()).equals(List.of(30_002L, 30_001L))
                        && visibilityCollector.dropped() == 1,
                "dynamic pre-cap let a bright background source displace a visible source");

        AdvancedLight duplicateBody = entityLight(token, 30_010L, -1.0, 240, 10.0F);
        AdvancedLight duplicateHeld = new AdvancedLight(
                duplicateBody.stableId(),
                duplicateBody.generation(),
                LightSourceKind.ENTITY,
                -2.0,
                0.0,
                -1.0,
                duplicateBody.radius(),
                duplicateBody.red(),
                duplicateBody.green(),
                duplicateBody.blue(),
                duplicateBody.intensity(),
                Integer.MIN_VALUE,
                false,
                ShadowEmitterFootprint.empty(),
                LocalShadowSourceClass.CAMERA_HELD
        );
        BoundedDynamicLightCollector duplicateCollector = new BoundedDynamicLightCollector(
                token,
                2
        );
        duplicateCollector.offer(duplicateBody);
        duplicateCollector.offer(entityLight(token, 30_011L, -3.0, 1, 1.0F));
        duplicateCollector.offer(duplicateHeld);
        List<AdvancedLight> duplicateLights = duplicateCollector.finish();
        require(duplicateLights.size() == 2
                        && duplicateLights.getFirst().equals(duplicateHeld)
                        && new HashSet<>(stableIds(duplicateLights)).size() == 2,
                "camera-held/body duplicate consumed two dynamic-light slots");

        registry.publishDynamicFrame(token, retained, collector.offered());
        LightFrameSnapshot snapshot = registry.snapshotForFrame(0, 0, 0, 73);
        require(snapshot.dynamicLightCount() == 73 && snapshot.staticLightCount() == 0,
                "dynamic frame did not enter the shared snapshot");
        List<AdvancedLight> cameraOrdered = new ArrayList<>(retained);
        cameraOrdered.sort(FrameLightOrder.comparator(0.0, 0.0, 0.0));
        require(snapshot.lights().equals(cameraOrdered.subList(0, 73)),
                "dynamic collector and frame snapshot disagree on deterministic top-K");
    }

    private static void testPinnedDynamicExtractionHookDescriptor() {
        final String extractionDescriptor =
                "extractVisibleEntities(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V";
        final String visibilityTarget =
                "Lnet/minecraft/client/renderer/extract/LevelExtractor;isEntityVisible(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDD)Z";
        try {
            Method visibility = LevelExtractor.class.getDeclaredMethod(
                    "isEntityVisible",
                    Entity.class,
                    Frustum.class,
                    double.class,
                    double.class,
                    double.class
            );
            require(visibility.getReturnType() == boolean.class,
                    "pinned isEntityVisible return type drifted");
            LevelExtractor.class.getDeclaredMethod(
                    "extractVisibleEntities",
                    Camera.class,
                    Frustum.class,
                    DeltaTracker.class,
                    LevelRenderState.class
            );

            Class<?> mixin = Class.forName(
                    "com.metallum.mixin.lighting.LevelExtractorAdvancedLightMixin"
            );
            Method wrapper = null;
            WrapOperation hook = null;
            for (Method method : mixin.getDeclaredMethods()) {
                WrapOperation candidate = method.getAnnotation(WrapOperation.class);
                if (candidate != null) {
                    require(wrapper == null, "dynamic extraction mixin has multiple wrap operations");
                    wrapper = method;
                    hook = candidate;
                }
                require(!method.getName().equals("metallum$extractDynamicLight"),
                        "dynamic extraction still runs after the visibility filter");
            }
            require(wrapper != null && hook != null,
                    "dynamic extraction visibility wrapper is missing");
            require(List.of(hook.method()).contains(extractionDescriptor),
                    "dynamic extraction enclosing descriptor drifted");
            require(hook.at().length == 1 && hook.at()[0].target().equals(visibilityTarget),
                    "dynamic extraction no longer hooks the pinned visibility call");
            require(hook.require() == 1 && hook.allow() == 1,
                    "dynamic extraction hook does not fail closed on call-count drift");
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError("pinned dynamic extraction descriptor is unavailable", exception);
        }
    }

    private static void testCameraHeldShadowSemantics() {
        CameraHeldLightTracker tracker = new CameraHeldLightTracker();
        CameraHeldLightTracker.CameraPose firstPose = new CameraHeldLightTracker.CameraPose(
                10.0, 20.0, 30.0,
                0.0, 0.0, 1.0,
                0.0, 1.0, 0.0,
                1.0, 0.0, 0.0
        );
        CameraHeldLightTracker.CameraHeldLightAnchor main = tracker.update(
                71L, firstPose, CameraHeldLightTracker.HAND_SIDE_OFFSET, 0L
        );
        require(close(main.x(), 10.22) && close(main.y(), 19.80) && close(main.z(), 30.35),
                "first-person held anchor does not use the documented camera basis offsets");

        CameraHeldLightTracker.CameraPose movedPose = new CameraHeldLightTracker.CameraPose(
                100.0, 200.0, 300.0,
                0.0, 0.0, 1.0,
                0.0, 1.0, 0.0,
                1.0, 0.0, 0.0
        );
        CameraHeldLightTracker.CameraHeldLightAnchor midpoint = tracker.update(
                71L, movedPose, -CameraHeldLightTracker.HAND_SIDE_OFFSET,
                CameraHeldLightTracker.SIDE_SMOOTHING_NANOS / 2L
        );
        require(close(midpoint.x(), 100.0) && close(midpoint.y(), 199.80)
                        && close(midpoint.z(), 300.35),
                "camera movement was smoothed instead of only the hand-side transition");
        CameraHeldLightTracker.CameraHeldLightAnchor off = tracker.update(
                71L, movedPose, -CameraHeldLightTracker.HAND_SIDE_OFFSET,
                CameraHeldLightTracker.SIDE_SMOOTHING_NANOS * 2L
        );
        require(close(off.x(), 99.78), "off-hand side did not settle after the 100 ms blend");

        AdvancedLight block = exactBlockLight(91L, 0.0, 0.0, -10.0);
        AdvancedLight dynamic = entityLight(new LightWorldToken(1L, DIMENSION), 92L, 0.0, 1, 1.0F);
        AdvancedLight held = new AdvancedLight(
                93L, 1L, LightSourceKind.ENTITY,
                0.0, 0.0, -10.0,
                1.0F, 1.0F, 0.5F, 0.25F, 1.0F, Integer.MIN_VALUE,
                false, ShadowEmitterFootprint.empty(), LocalShadowSourceClass.CAMERA_HELD
        );
        require(block.shadowSourceClass() == LocalShadowSourceClass.STATIC_CACHE
                        && dynamic.shadowSourceClass() == LocalShadowSourceClass.ENTITY_DYNAMIC
                        && held.shadowSourceClass() == LocalShadowSourceClass.CAMERA_HELD,
                "light sources did not receive the required static/entity/camera shadow classes");
        require(FrameLightOrder.materiallyOutranks(held, block, 0.0, 0.0, 0.0)
                        && !FrameLightOrder.materiallyOutranks(block, held, 0.0, 0.0, 0.0),
                "camera-held source class is not protected by dynamic admission hysteresis");

        AdvancedLightRegistry guardRegistry = new AdvancedLightRegistry();
        Object guardWorld = new Object();
        LightWorldToken guardToken = guardRegistry.openWorld(guardWorld, DIMENSION);
        guardRegistry.recordBlockChange(
                guardWorld,
                DIMENSION,
                1L,
                0,
                94L,
                exactTemplate(240, 0.0, 0.0, -10.0, 1.0F, 10.0F)
        );
        AdvancedLight guardHeld = new AdvancedLight(
                95L, guardToken.generation(), LightSourceKind.ENTITY,
                11.5, 0.0, -10.0,
                1.0F, 1.0F, 0.5F, 0.25F, 1.0F, Integer.MIN_VALUE,
                false, ShadowEmitterFootprint.empty(), LocalShadowSourceClass.CAMERA_HELD
        );
        DirectLightFrustum guardFrustum = directLightFrustum(Matrix4.identity());
        require(guardFrustum.classify(guardHeld) == DirectLightFrustum.Tier.GUARD_BAND,
                "camera-held guard-band regression fixture is not in the guard band");
        guardRegistry.publishDynamicFrame(guardToken, List.of(guardHeld), 1);
        LightFrameSnapshot guardSnapshot = guardRegistry.snapshotForFrame(
                guardFrustum,
                2,
                2
        );
        require(guardSnapshot.lights().size() == 2
                        && guardSnapshot.lights().getFirst().stableId() == guardHeld.stableId(),
                "camera-held guard-band source lost the protected upload prefix");

        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        Object world = new Object();
        LightWorldToken token = registry.openWorld(world, DIMENSION);
        int candidateCap = AdvancedLightingLayout.MAX_GPU_CANDIDATE_LIGHTS;
        for (int index = 0; index < candidateCap; index++) {
            registry.recordBlockChange(
                    world,
                    DIMENSION,
                    index / 256L,
                    index & 255,
                    1_000_000L + index,
                    exactTemplate(1, index, 0.0, -10.0, 1.0F, 1.0F)
            );
        }
        AdvancedLight protectedHeld = new AdvancedLight(
                2_000_000L, token.generation(), LightSourceKind.ENTITY,
                0.0, 0.0, -10.0,
                1.0F, 1.0F, 0.5F, 0.25F, 1.0F, Integer.MIN_VALUE,
                false, ShadowEmitterFootprint.empty(), LocalShadowSourceClass.CAMERA_HELD
        );
        registry.publishDynamicFrame(token, List.of(protectedHeld), 1);
        LightFrameSnapshot snapshot = registry.snapshotForFrame(
                0.0, 0.0, 0.0, candidateCap
        );
        require(snapshot.lights().size() == candidateCap
                        && snapshot.lights().getFirst().stableId() == protectedHeld.stableId()
                        && snapshot.dynamicLightCount() == 1
                        && snapshot.droppedLightCount() == 1,
                "camera-held light did not survive the full 4096-candidate top-K");
    }

    private static void testBlockOverridesDoNotStartStaticRegistryWork() {
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        Object world = new Object();
        for (int update = 0; update < 1000; update++) {
            int localIndex = update & 4095;
            registry.recordBlockChange(
                    world,
                    DIMENSION,
                    update >>> 12,
                    localIndex,
                    update + 1L,
                    (update & 1) == 0 ? template(update, update, 0, 0) : null
            );
        }
        LightRegistryTelemetry telemetry = registry.telemetry();
        require(telemetry.blockOverrides() == 1000L
                        && telemetry.staticTasksStarted() == 0L
                        && telemetry.acceptedPublications() == 0L,
                "block overrides started static registry work: " + telemetry);
    }

    private static void testDisabledCollectionPathIsZeroWork() {
        AdvancedLightingRuntime.reset();
        require(!AdvancedLightingRuntime.shouldCollect(),
                "runtime reset did not disable collection");
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        if (AdvancedLightingRuntime.shouldCollect()) {
            registry.observeHook(AdvancedLightRegistry.Hook.STATIC_TASK);
            registry.beginSectionTask(new Object(), DIMENSION, 1L);
        }
        LightRegistryTelemetry telemetry = registry.telemetry();
        require(telemetry.worldTransitions() == 0L
                        && telemetry.staticTasksStarted() == 0L
                        && telemetry.blockOverrides() == 0L
                        && telemetry.dynamicFrames() == 0L
                        && registry.readiness().observedHookMask() == 0,
                "disabled collection path mutated registry state: " + telemetry);
    }

    private static void testReadinessCoverage() {
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        require(registry.readiness().structuralReady()
                        && registry.readiness().healthy()
                        && !registry.readiness().runtimeHooksCovered(),
                "fresh registry readiness contract mismatch");
        for (AdvancedLightRegistry.Hook hook : AdvancedLightRegistry.Hook.values()) {
            registry.observeHook(hook);
        }
        require(registry.readiness().runtimeHooksCovered()
                        && registry.readiness().observedHookMask()
                        == registry.readiness().requiredHookMask(),
                "runtime hook coverage did not reach readiness");
    }

    private static void testRegistryFailureAdmissionGate() {
        AdvancedLightingRuntime.reset();
        AdvancedLightingRuntime.configureRequested(true);
        AdvancedLightingRuntime.reportNativeAdmission(true, "");
        AdvancedLightingRuntime.reportShaderAdmission(true, "");
        AdvancedLightingRuntime.admitGeneration(true);

        AdvancedLightRegistry registry = AdvancedLightRegistry.global();
        registry.failClosed("synthetic registry failure", new IllegalStateException("boom"));
        require(!registry.readiness().healthy()
                        && registry.readiness().failureCount() == 1L
                        && registry.readiness().failureReason().contains("IllegalStateException"),
                "registry health did not retain its fail-closed reason");
        require(!AdvancedLightingRuntime.isActive()
                        && !AdvancedLightingRuntime.admission().ready()
                        && !AdvancedLightingRuntime.shouldCollect(),
                "registry failure did not atomically reject Advanced lighting");
        AdvancedLightingRuntime.reset();
    }

    private static void testStaleRegistryFailureCannotPoisonResetAdmission() {
        AdvancedLightingRuntime.reset();
        AdvancedLightingRuntime.configureRequested(true);
        AdvancedLightingRuntime.reportNativeAdmission(true, "");
        AdvancedLightingRuntime.reportShaderAdmission(true, "");
        AdvancedLightingRuntime.admitGeneration(true);

        AdvancedLightRegistry registry = AdvancedLightRegistry.global();
        AtomicReference<Throwable> workerFailure = new AtomicReference<>();
        Thread delayedFailure = new Thread(() -> {
            try {
                registry.failClosed("old renderer failure", null);
            } catch (Throwable failure) {
                workerFailure.set(failure);
            }
        }, "metallum-stale-registry-failure-test");

        synchronized (AdvancedLightingRuntime.class) {
            delayedFailure.start();
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (registry.readiness().healthy()
                    && delayedFailure.isAlive()
                    && System.nanoTime() < deadline) {
                Thread.onSpinWait();
            }
            require(!registry.readiness().healthy(),
                    "failure worker did not reach the registry/runtime handoff");

            // Re-enter the runtime monitor and fully admit the replacement before the old report.
            AdvancedLightingRuntime.reset();
            AdvancedLightingRuntime.configureRequested(true);
            AdvancedLightingRuntime.reportNativeAdmission(true, "");
            AdvancedLightingRuntime.reportShaderAdmission(true, "");
            AdvancedLightingRuntime.admitGeneration(true);
        }
        try {
            delayedFailure.join(5_000L);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError("stale registry failure test was interrupted", exception);
        }
        require(!delayedFailure.isAlive() && workerFailure.get() == null,
                "failure worker did not finish cleanly: " + workerFailure.get());
        require(registry.readiness().healthy()
                        && AdvancedLightingRuntime.isActive()
                        && AdvancedLightingRuntime.admission().ready()
                        && AdvancedLightingRuntime.shouldCollect(),
                "stale registry failure report poisoned the reset renderer generation");
        AdvancedLightingRuntime.reset();
    }

    private static void testUnlockedSnapshotConsistencyAndZeroDrift() {
        // 1. Verify merge-sort (>24 lights), max-heap eviction, CAMERA_HELD prefix,
        //    and clean vs override-surviving publishAccepted precomputation parity.
        AdvancedLightRegistry registry = new AdvancedLightRegistry();
        AdvancedLightRegistry oracle = new AdvancedLightRegistry();
        Object world = new Object();
        LightWorldToken token = registry.openWorld(world, DIMENSION);
        Object oracleWorld = new Object();
        LightWorldToken oracleToken = oracle.openWorld(oracleWorld, DIMENSION);

        // Section 1: clean precompaction via publishAccepted.
        LightSectionTask cleanTask = registry.beginSectionTask(world, DIMENSION, 10L);
        LightSectionTask oracleCleanTask = oracle.beginSectionTask(oracleWorld, DIMENSION, 10L);
        Map<Integer, LightTemplate> cleanMap = new HashMap<>();
        for (int i = 0; i < 64; i++) {
            double z = (i & 1) == 0 ? -(4.0 + i) : 12.0 + i;
            cleanMap.put(i, exactTemplate(50 + (i % 7), (i % 8) - 3.5, (i / 8) * 0.5, z,
                    3.0F + (i % 4), 1.0F + (i % 3) * 0.5F));
        }
        require(registry.publishAccepted(candidate(cleanTask, cleanMap))
                        && oracle.publishAccepted(candidate(oracleCleanTask, cleanMap)),
                "clean precompaction publish failed");

        // Section 2: registry begins task before an override (surviving-override lock re-compaction),
        // while oracle puts the final entry directly in base (clean unlocked precompaction).
        LightSectionTask overrideTask = registry.beginSectionTask(world, DIMENSION, 20L);
        LightSectionTask oracleOverrideTask = oracle.beginSectionTask(oracleWorld, DIMENSION, 20L);
        Map<Integer, LightTemplate> baseMap = new HashMap<>();
        List<LightSectionCandidate.Entry> oracleEntries = new ArrayList<>();
        LightTemplate overrideTemplate = exactTemplate(240, 0.5, 0.5, -5.0, 8.0F, 4.0F);
        for (int i = 0; i < 40; i++) {
            LightTemplate t = exactTemplate(80 + (i % 5), -2.0 + (i % 5), 0.5, -10.0 - i, 4.0F, 1.5F);
            baseMap.put(i, t);
            if (i == 5) {
                oracleEntries.add(new LightSectionCandidate.Entry(
                        5, overrideTemplate.materialize(990_005L, 1L)
                ));
            } else {
                oracleEntries.add(new LightSectionCandidate.Entry(
                        i, t.materialize(StableLightIds.block(DIMENSION, i & 15, i >>> 8, (i >>> 4) & 15), 1L)
                ));
            }
        }
        registry.recordBlockChange(world, DIMENSION, 20L, 5, 990_005L, overrideTemplate);
        LightSectionCandidate oracleCleanOverrideCandidate = new LightSectionCandidate(
                oracleOverrideTask,
                oracleEntries,
                StaticLightSectionScanner.BLOCKS_PER_SECTION,
                oracleEntries.size()
        );
        require(registry.publishAccepted(candidate(overrideTask, baseMap))
                        && oracle.publishAccepted(oracleCleanOverrideCandidate),
                "override-surviving vs clean precompaction publish failed");

        AdvancedLight held = new AdvancedLight(
                888_888L, token.generation(), LightSourceKind.ENTITY,
                0.0, 0.0, -2.0, 4.0F, 1.0F, 0.8F, 0.6F, 2.0F, Integer.MIN_VALUE,
                false, ShadowEmitterFootprint.empty(), LocalShadowSourceClass.CAMERA_HELD
        );
        AdvancedLight oracleHeld = held.withGeneration(oracleToken.generation());
        registry.publishDynamicFrame(token, List.of(held), 1);
        oracle.publishDynamicFrame(oracleToken, List.of(oracleHeld), 1);

        DirectLightFrustum frustum = directLightFrustum(Matrix4.identity());
        for (int cap : new int[] {0, 1, 17, 25, 40, 128, AdvancedLightRegistry.MAX_FRAME_LIGHTS}) {
            LightFrameSnapshot direct = registry.snapshotForFrame(frustum, cap, cap);
            LightFrameSnapshot directOracle = oracle.snapshotForFrame(frustum, cap, cap);
            require(sameLightShadingInputs(direct.lights(), directOracle.lights())
                            && direct.droppedLightCount() == directOracle.droppedLightCount(),
                    "direct snapshot drifted at cap=" + cap);
            List<AdvancedLight> expectedDirect = new ArrayList<>(direct.lights());
            expectedDirect.sort((a, b) -> {
                boolean ah = a.shadowSourceClass() == LocalShadowSourceClass.CAMERA_HELD;
                boolean bh = b.shadowSourceClass() == LocalShadowSourceClass.CAMERA_HELD;
                if (ah != bh) return ah ? -1 : 1;
                int ta = frustum.classify(a).compareTo(frustum.classify(b));
                return ta != 0 ? ta : FrameLightOrder.directComparator(0.0, 0.0, 0.0).compare(a, b);
            });
            require(direct.lights().equals(expectedDirect),
                    "direct FrameScratch heap/mergeSort broke canonical order at cap=" + cap);

            int admLimit = Math.min(cap, 16);
            LightFrameSnapshot legacy = registry.snapshotForFrame(0.0, 0.0, 0.0, cap, admLimit);
            LightFrameSnapshot legacyOracle = oracle.snapshotForFrame(0.0, 0.0, 0.0, cap, admLimit);
            require(sameLightShadingInputs(legacy.lights(), legacyOracle.lights())
                            && legacy.droppedLightCount() == legacyOracle.droppedLightCount(),
                    "legacy admission snapshot drifted at cap=" + cap);
            if (cap > 0) {
                require(legacy.lights().getFirst().stableId() == held.stableId()
                                && direct.lights().getFirst().stableId() == held.stableId(),
                        "CAMERA_HELD prefix was lost at cap=" + cap);
            }
        }

        // 2. Concurrent unlocked snapshots under live publishAccepted/recordBlockChange/removeSectionIfOwner.
        AdvancedLightRegistry concurrentRegistry = new AdvancedLightRegistry();
        Object concurrentWorld = new Object();
        LightWorldToken concurrentToken = concurrentRegistry.openWorld(concurrentWorld, DIMENSION);
        concurrentRegistry.publishDynamicFrame(concurrentToken, List.of(
                held.withGeneration(concurrentToken.generation())
        ), 1);
        AtomicBoolean stop = new AtomicBoolean(false);
        AtomicReference<Throwable> threadError = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(4);

        Thread staticWriter = new Thread(() -> {
            started.countDown();
            try {
                for (int step = 0; !stop.get() && step < 400; step++) {
                    long key = step % 8;
                    LightSectionTask task = concurrentRegistry.beginSectionTask(
                            concurrentWorld, DIMENSION, key);
                    Map<Integer, LightTemplate> entries = new HashMap<>();
                    for (int i = 0; i < 8; i++) {
                        entries.put(i, exactTemplate(50 + i, key * 16.0 + i, 0.5, -10.0, 5.0F, 1.5F));
                    }
                    concurrentRegistry.publishAccepted(candidate(task, entries));
                    if ((step & 7) == 0) {
                        concurrentRegistry.removeSectionIfOwner(concurrentWorld, key, task.ownerToken());
                    }
                }
            } catch (Throwable failure) {
                threadError.compareAndSet(null, failure);
            }
        }, "metallum-l3-static-writer");

        Thread overrideWriter = new Thread(() -> {
            started.countDown();
            try {
                for (int step = 0; !stop.get() && step < 500; step++) {
                    long key = step % 8;
                    int localIndex = step % 16;
                    concurrentRegistry.recordBlockChange(
                            concurrentWorld,
                            DIMENSION,
                            key,
                            localIndex,
                            800_000L + (key << 12) + localIndex,
                            (step & 1) == 0
                                    ? exactTemplate(120, key * 16.0 + localIndex, 1.5, -12.0, 6.0F, 2.0F)
                                    : null
                    );
                }
            } catch (Throwable failure) {
                threadError.compareAndSet(null, failure);
            }
        }, "metallum-l3-override-writer");

        Thread directReader = new Thread(() -> {
            started.countDown();
            try {
                DirectLightFrustum readerView = directLightFrustum(Matrix4.identity());
                for (int step = 0; !stop.get() && step < 600; step++) {
                    LightFrameSnapshot snap = concurrentRegistry.snapshotForFrameIfHealthy(
                            readerView, 32, 32
                    );
                    if (snap != null) {
                        require(snap.lights().size() <= 32
                                        && snap.staticLightCount() + snap.dynamicLightCount()
                                        == snap.lights().size(),
                                "concurrent direct snapshot produced inconsistent counts");
                    }
                }
            } catch (Throwable failure) {
                threadError.compareAndSet(null, failure);
            }
        }, "metallum-l3-direct-reader");

        Thread legacyReader = new Thread(() -> {
            started.countDown();
            try {
                for (int step = 0; !stop.get() && step < 600; step++) {
                    LightFrameSnapshot snap = concurrentRegistry.snapshotForFrame(
                            0.0, 0.0, 0.0, 32, 16
                    );
                    require(snap.lights().size() <= 32
                                    && snap.staticLightCount() + snap.dynamicLightCount()
                                    == snap.lights().size(),
                            "concurrent legacy snapshot produced inconsistent counts");
                }
            } catch (Throwable failure) {
                threadError.compareAndSet(null, failure);
            }
        }, "metallum-l3-legacy-reader");

        staticWriter.start();
        overrideWriter.start();
        directReader.start();
        legacyReader.start();
        try {
            require(started.await(5L, TimeUnit.SECONDS), "concurrent snapshot threads did not start");
            staticWriter.join(10_000L);
            overrideWriter.join(10_000L);
            stop.set(true);
            directReader.join(10_000L);
            legacyReader.join(10_000L);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new AssertionError("concurrent unlocked snapshot test interrupted", exception);
        } finally {
            stop.set(true);
        }
        require(threadError.get() == null
                        && !staticWriter.isAlive()
                        && !overrideWriter.isAlive()
                        && !directReader.isAlive()
                        && !legacyReader.isAlive(),
                "concurrent unlocked snapshot stress failed: " + threadError.get());

        // 3. Health failClosed/reset gate remains strict under snapshotForFrameIfHealthy.
        concurrentRegistry.failClosed("unlocked fail-closed check", null);
        require(concurrentRegistry.snapshotForFrameIfHealthy(frustum, 32, 32) == null
                        && concurrentRegistry.snapshotForFrameIfHealthy(0.0, 0.0, 0.0, 32, 16) == null,
                "unhealthy registry returned a snapshot");
        concurrentRegistry.resetAdmissionHealth();
        concurrentRegistry.openWorld(concurrentWorld, DIMENSION);
        require(concurrentRegistry.snapshotForFrameIfHealthy(frustum, 32, 32) != null,
                "reset healthy registry failed to resume snapshots");
        AdvancedLightingRuntime.reset();
    }

    private static LightSectionCandidate candidate(
            final LightSectionTask task,
            final Map<Integer, LightTemplate> lights
    ) {
        Map<Integer, LightTemplate> copy = new HashMap<>(lights);
        return StaticLightSectionScanner.scan(
                task,
                0,
                0,
                0,
                AdvancedLightRegistry.MAX_LIGHTS_PER_SECTION,
                (localIndex, x, y, z) -> copy.get(localIndex)
        );
    }

    private static void addAdmissionBoundaryLights(
            final AdvancedLightRegistry registry,
            final Object world,
            final String dimension,
            final boolean reverse
    ) {
        List<Long> ids = reverse
                ? List.of(300L, 200L, 100L)
                : List.of(100L, 200L, 300L);
        for (long stableId : ids) {
            LightTemplate light = switch ((int) stableId) {
                case 100 -> exactTemplate(100, -20.0, 0.0, 0.0, 4.0F, 1.0F);
                case 200 -> exactTemplate(100, 20.0, 0.0, 0.0, 4.0F, 1.0F);
                case 300 -> exactTemplate(100, 0.0, 20.0, 0.0, 4.0F, 1.0F);
                default -> throw new AssertionError("Unexpected admission fixture id " + stableId);
            };
            registry.recordBlockChange(
                    world,
                    dimension,
                    stableId,
                    (int) (stableId / 100L),
                    stableId,
                    light
            );
        }
    }

    private static DirectLightFrustum directLightFrustum(final Matrix4 view) {
        return directLightFrustum(view, FrameState.CameraPosition.ORIGIN);
    }

    private static DirectLightFrustum directLightFrustum(
            final Matrix4 view,
            final FrameState.CameraPosition camera
    ) {
        Matrix4 projection = perspective90Projection(0.1, 100.0);
        FrameState.Transforms transforms = new FrameState.Transforms(
                Matrix4.identity(),
                view,
                projection,
                Matrix4.identity(),
                view,
                projection
        );
        return DirectLightFrustum.from(new FrameCapture(
                transforms,
                camera,
                1.0 / 60.0,
                0.1,
                100.0,
                1L,
                1L
        ));
    }

    private static Matrix4 perspective90Projection(
            final double nearPlane,
            final double farPlane
    ) {
        double depthScale = -(farPlane + nearPlane) / (farPlane - nearPlane);
        double depthTranslation = -(2.0 * farPlane * nearPlane) / (farPlane - nearPlane);
        return Matrix4.of(
                1.0, 0.0, 0.0, 0.0,
                0.0, 1.0, 0.0, 0.0,
                0.0, 0.0, depthScale, -1.0,
                0.0, 0.0, depthTranslation, 0.0
        );
    }

    private static Matrix4 yaw180View() {
        return Matrix4.of(
                -1.0, 0.0, 0.0, 0.0,
                0.0, 1.0, 0.0, 0.0,
                0.0, 0.0, -1.0, 0.0,
                0.0, 0.0, 0.0, 1.0
        );
    }

    private static void publishDenseLavaSection(
            final AdvancedLightRegistry registry,
            final Object world,
            final long sectionKey,
            final BlockState lavaState
    ) {
        LightSectionTask task = registry.beginSectionTask(world, DIMENSION, sectionKey);
        LightSectionCandidate candidate = StaticLightSectionScanner.scan(
                task,
                0,
                0,
                0,
                AdvancedLightRegistry.MAX_LIGHTS_PER_SECTION,
                (localIndex, blockX, blockY, blockZ) -> MinecraftLightPolicy.block(
                        lavaState, blockX, blockY, blockZ
                )
        );
        require(candidate.emittedLightCount() == StaticLightSectionScanner.BLOCKS_PER_SECTION
                        && registry.publishAccepted(candidate),
                "dense real-lava section was not published");
    }

    private static boolean sameLightReferences(
            final List<AdvancedLight> first,
            final List<AdvancedLight> second
    ) {
        if (first.size() != second.size()) {
            return false;
        }
        for (int index = 0; index < first.size(); index++) {
            if (first.get(index) != second.get(index)) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameLightShadingInputs(
            final List<AdvancedLight> first,
            final List<AdvancedLight> second
    ) {
        if (first.size() != second.size()) {
            return false;
        }
        for (int index = 0; index < first.size(); index++) {
            AdvancedLight left = first.get(index);
            AdvancedLight right = second.get(index);
            if (left.stableId() != right.stableId()
                    || left.kind() != right.kind()
                    || Double.doubleToRawLongBits(left.x()) != Double.doubleToRawLongBits(right.x())
                    || Double.doubleToRawLongBits(left.y()) != Double.doubleToRawLongBits(right.y())
                    || Double.doubleToRawLongBits(left.z()) != Double.doubleToRawLongBits(right.z())
                    || Float.floatToRawIntBits(left.radius())
                    != Float.floatToRawIntBits(right.radius())
                    || Float.floatToRawIntBits(left.red()) != Float.floatToRawIntBits(right.red())
                    || Float.floatToRawIntBits(left.green()) != Float.floatToRawIntBits(right.green())
                    || Float.floatToRawIntBits(left.blue()) != Float.floatToRawIntBits(right.blue())
                    || Float.floatToRawIntBits(left.intensity())
                    != Float.floatToRawIntBits(right.intensity())
                    || left.priority() != right.priority()
                    || left.denseCellEligible() != right.denseCellEligible()
                    || !left.shadowEmitterFootprint().equals(right.shadowEmitterFootprint())
                    || left.shadowSourceClass() != right.shadowSourceClass()) {
                return false;
            }
        }
        return true;
    }

    private static LightTemplate exactTemplate(
            final int priority,
            final double x,
            final double y,
            final double z,
            final float radius,
            final float intensity
    ) {
        return new LightTemplate(
                LightSourceKind.BLOCK,
                x,
                y,
                z,
                radius,
                1.0F,
                0.25F,
                0.05F,
                intensity,
                priority
        );
    }

    private static AdvancedLight lavaLike(
            final long stableId,
            final int blockX,
            final int blockY,
            final int blockZ
    ) {
        return new AdvancedLight(
                stableId,
                1L,
                LightSourceKind.BLOCK,
                blockX + 0.5,
                blockY + 0.5,
                blockZ + 0.5,
                12.75F,
                1.0F,
                0.08F,
                0.004F,
                3.15F,
                240,
                true
        );
    }

    private static AdvancedLight entityLight(
            final LightWorldToken token,
            final long stableId,
            final double x,
            final int priority,
            final float intensity
    ) {
        return new AdvancedLight(
                stableId,
                token.generation(),
                LightSourceKind.ENTITY,
                x,
                0.0,
                -10.0,
                2.0F,
                1.0F,
                0.25F,
                0.05F,
                intensity,
                priority
        );
    }

    private static AdvancedLight exactBlockLight(
            final long stableId,
            final double x,
            final double y,
            final double z
    ) {
        return new AdvancedLight(
                stableId,
                1L,
                LightSourceKind.BLOCK,
                x,
                y,
                z,
                12.75F,
                1.0F,
                0.08F,
                0.004F,
                3.15F,
                240
        );
    }

    private static double radialContribution(
            final AdvancedLight light,
            final double x,
            final double y,
            final double z
    ) {
        double dx = light.x() - x;
        double dy = light.y() - y;
        double dz = light.z() - z;
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double range = Math.max(1.0 - distance / light.radius(), 0.0);
        return light.intensity() * range * range;
    }

    private static double integratedRadialEnergy(final AdvancedLight light) {
        return light.intensity() * light.radius() * light.radius() * light.radius();
    }

    private static double relativeError(final double actual, final double expected) {
        return Math.abs(actual - expected) / Math.max(Math.abs(expected), 1.0e-12);
    }

    private static LightTemplate template(
            final int priority,
            final double x,
            final double y,
            final double z
    ) {
        return new LightTemplate(
                LightSourceKind.BLOCK,
                x + 0.5,
                y + 0.5,
                z + 0.5,
                8.0F,
                1.0F,
                0.25F,
                0.05F,
                2.0F,
                priority
        );
    }

    private static List<Long> stableIds(final List<AdvancedLight> lights) {
        return lights.stream().map(AdvancedLight::stableId).toList();
    }

    private static boolean close(final float actual, final float expected) {
        return Math.abs(actual - expected) <= 1.0e-6F;
    }

    private static boolean close(final double actual, final double expected) {
        return Math.abs(actual - expected) <= 1.0e-9;
    }

    private static void require(final boolean condition, final String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
