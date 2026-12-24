package com.metallum.client.material.labpbr;

import com.metallum.Metallum;
import com.metallum.mixin.material.labpbr.MultiPartModelAccessor;
import com.metallum.mixin.material.labpbr.SingleVariantAccessor;
import com.metallum.mixin.material.labpbr.WeightedVariantsAccessor;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.SingleVariant;
import net.minecraft.client.renderer.block.dispatch.WeightedVariants;
import net.minecraft.client.renderer.block.dispatch.multipart.MultiPartModel;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Builds a fail-closed sprite-use map from the installed baked block models. This work runs only
 * after resource models and synchronized block tags are current, never in Sodium's mesh workers.
 */
public final class ThinSssSpriteIndex {
    private static final TagKey<Block> MINECRAFT_LEAVES = TagKey.create(
            Registries.BLOCK, Identifier.fromNamespaceAndPath("minecraft", "leaves"));
    private static final TagKey<Block> OPTIONAL_MATERIALS = TagKey.create(
            Registries.BLOCK, Identifier.fromNamespaceAndPath("metallum", "thin_sss_default"));

    private static final ThinSssGenerationState GENERATION = new ThinSssGenerationState();
    @Nullable private static BlockStateModelSet currentModels;

    private ThinSssSpriteIndex() {}

    public static synchronized void beginResourceReload() {
        GENERATION.beginResourceReload();
        // The currently applied server tags remain authoritative until a replacement packet
        // arrives. The new model generation will be indexed only after it is published.
        currentModels = null;
        LabPbrAtlasRegistry.setDefaultSssSprites(Set.of());
        logGate("resource_reload_begin");
    }

    /** Drops the server-specific fallback at disconnect while retaining the valid baked models. */
    public static synchronized void clientDisconnected() {
        GENERATION.disconnected();
        LabPbrAtlasRegistry.rebuildForDefaultSssSprites(Set.of());
    }

    /** Stores a candidate model generation without exposing it before the full reload completes. */
    public static synchronized void modelsStaged(BlockStateModelSet models) {
        GENERATION.modelsStaged();
        currentModels = models;
        logGate("models_staged");
    }

    public static synchronized void modelsReloadFinished(BlockStateModelSet models) {
        GENERATION.modelsReloadFinished();
        currentModels = models;
        logGate("models_reload_finished");
        publishIfReady();
    }

    /** Called only after the client has applied the complete block-tag packet. */
    public static synchronized void tagsApplied() {
        GENERATION.tagsApplied();
        logGate("tags_applied");
        publishIfReady();
    }

    /** Integrated servers share the current registry tags instead of sending a tag-update packet. */
    public static synchronized void localServerTagsAvailable() {
        if (!GENERATION.snapshot().tagsReady()) {
            GENERATION.tagsApplied();
            logGate("singleplayer_shared_tags_ready");
            publishIfReady();
        }
    }

    private static void logGate(String event) {
        ThinSssGenerationState.Snapshot snapshot = GENERATION.snapshot();
        Metallum.LOGGER.info(
                "Thin SSS index event={} generation={} active={} models_ready={} tags_ready={} model_set_present={}",
                event, snapshot.revision(), ThinSssConfig.activeForThisRun(), snapshot.modelsReady(),
                snapshot.tagsReady(), currentModels != null);
    }

    private static void publishIfReady() {
        if (!ThinSssConfig.activeForThisRun()) {
            LabPbrAtlasRegistry.setDefaultSssSprites(Set.of());
            return;
        }
        ThinSssGenerationState.Snapshot snapshot = GENERATION.snapshot();
        if (!snapshot.publishable() || currentModels == null) {
            Metallum.LOGGER.info(
                    "Thin SSS index waiting generation={} models_ready={} tags_ready={} model_set_present={}",
                    snapshot.revision(), snapshot.modelsReady(), snapshot.tagsReady(), currentModels != null);
            return;
        }
        try {
            IndexResult result = build(currentModels);
            if (!GENERATION.isCurrentAndPublishable(snapshot)) {
                Metallum.LOGGER.info("Thin SSS index discarded stale generation={}", snapshot.revision());
                return;
            }
            LabPbrAtlasRegistry.rebuildForDefaultSssSprites(result.fallbackSprites());
            Metallum.LOGGER.info(
                    "Thin SSS model index generation={} admitted={} target_blocks={} target_states={} "
                            + "leaf_blocks={} leaf_states={} leaf_sprites={} leaf_eligible={} "
                            + "plant_blocks={} plant_states={} plant_sprites={} plant_eligible={} "
                            + "unresolved_target_models={} unresolved_non_target_models={}",
                    snapshot.revision(), result.fallbackSprites().size(), result.targetBlocks(),
                    result.targetStates(), result.leafBlocks(), result.leafStates(), result.leafSprites(),
                    result.eligibleLeafSprites(), result.plantBlocks(), result.plantStates(),
                    result.plantSprites(), result.eligiblePlantSprites(), result.unresolvedTargetModels(),
                    result.unresolvedNonTargetModels());
            List<String> excludedPlantSprites = result.plantFallbackExclusions();
            if (!excludedPlantSprites.isEmpty()) {
                Metallum.LOGGER.info("Thin SSS plant fallback exclusions={}", String.join(",", excludedPlantSprites));
            }
        } catch (RuntimeException | LinkageError failure) {
            LabPbrAtlasRegistry.rebuildForDefaultSssSprites(Set.of());
            Metallum.LOGGER.warn("Thin SSS model graph is unknown; disabling tag fallback for this generation", failure);
        }
    }

    private static IndexResult build(BlockStateModelSet models) {
        ThinSssSpriteEligibility uses = new ThinSssSpriteEligibility();
        List<BlockStateModelPart> parts = new ArrayList<>();
        Set<Identifier> leafTargetSprites = new HashSet<>();
        Set<Identifier> plantTargetSprites = new HashSet<>();
        int targetBlocks = 0;
        int targetStates = 0;
        int leafBlocks = 0;
        int leafStates = 0;
        int plantBlocks = 0;
        int plantStates = 0;

        for (Block block : BuiltInRegistries.BLOCK) {
            BlockState defaultState = block.defaultBlockState();
            Identifier blockId = BuiltInRegistries.BLOCK.getKey(block);
            boolean leafBlock = defaultState.is(MINECRAFT_LEAVES);
            boolean plantBlock = ThinSssMaterialPolicy.isVanillaPlant(blockId);
            boolean targetBlock = ThinSssMaterialPolicy.isDefaultTarget(
                    blockId, leafBlock, defaultState.is(OPTIONAL_MATERIALS));
            if (targetBlock) targetBlocks++;
            if (leafBlock) leafBlocks++;
            if (plantBlock) plantBlocks++;
            Set<Identifier> blockTargetSprites = new HashSet<>();
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                if (targetBlock) {
                    targetStates++;
                    if (leafBlock) leafStates++;
                    if (plantBlock) plantStates++;
                }
                try {
                    BlockStateModel model = models.get(state);
                    if (model == null) {
                        // A missing target model loses only its own fallback coverage. A missing
                        // non-target model may hide a shared sprite and therefore blocks fallback.
                        uses.recordUnresolvedModel(targetBlock);
                        continue;
                    }
                    boolean complete;
                    if (model == models.missingModel()) {
                        // Missing-model quads render the shared missing sprite. Count that use as
                        // non-target even when a broken tagged model points at it.
                        complete = collectGraph(model, state, false, uses, parts, blockTargetSprites);
                    } else {
                        complete = collectGraph(model, state, targetBlock, uses, parts, blockTargetSprites);
                    }
                    if (!complete) uses.recordUnresolvedModel(targetBlock);
                } catch (RuntimeException | LinkageError failure) {
                    // Scope the failure to this state. If it is a non-target state, complete
                    // sprite exclusivity cannot be proven, so eligibility decides fail-closed.
                    uses.recordUnresolvedModel(targetBlock);
                }
            }
            if (leafBlock) leafTargetSprites.addAll(blockTargetSprites);
            if (plantBlock) plantTargetSprites.addAll(blockTargetSprites);
        }

        if (uses.unresolvedNonTargetModels() != 0) {
            Metallum.LOGGER.warn(
                    "Thin SSS: {} non-target block-state model graph(s) could not enumerate every sprite; "
                            + "disabling tag fallback for this generation",
                    uses.unresolvedNonTargetModels());
            return summarize(Set.of(), targetBlocks, targetStates, leafBlocks, leafStates,
                    leafTargetSprites, plantBlocks, plantStates, plantTargetSprites, uses);
        }
        if (uses.unresolvedTargetModels() != 0) {
            Metallum.LOGGER.warn(
                    "Thin SSS: {} target block-state model graph(s) could not enumerate every sprite; "
                            + "those states have no tag fallback, while proven target-only sprites remain eligible",
                    uses.unresolvedTargetModels());
        }
        return summarize(uses.eligibleSprites(), targetBlocks, targetStates, leafBlocks, leafStates,
                leafTargetSprites, plantBlocks, plantStates, plantTargetSprites, uses);
    }

    private static IndexResult summarize(Set<Identifier> eligible, int targetBlocks, int targetStates,
            int leafBlocks, int leafStates, Set<Identifier> leafSprites, int plantBlocks, int plantStates,
            Set<Identifier> plantSprites, ThinSssSpriteEligibility uses) {
        List<String> plantFallbackExclusions = plantSprites.stream()
                .filter(sprite -> !eligible.contains(sprite))
                .sorted(Comparator.comparing(Identifier::toString))
                .map(sprite -> sprite + ":" + uses.exclusionReason(sprite))
                .toList();
        return new IndexResult(eligible, targetBlocks, targetStates, leafBlocks, leafStates,
                leafSprites.size(), intersectionSize(leafSprites, eligible), plantBlocks, plantStates,
                plantSprites.size(), intersectionSize(plantSprites, eligible), plantFallbackExclusions,
                uses.unresolvedTargetModels(), uses.unresolvedNonTargetModels());
    }

    private static int intersectionSize(Set<Identifier> left, Set<Identifier> right) {
        int count = 0;
        for (Identifier value : left) if (right.contains(value)) count++;
        return count;
    }

    private record IndexResult(Set<Identifier> fallbackSprites, int targetBlocks, int targetStates,
            int leafBlocks, int leafStates, int leafSprites, int eligibleLeafSprites,
            int plantBlocks, int plantStates, int plantSprites, int eligiblePlantSprites,
            List<String> plantFallbackExclusions,
            int unresolvedTargetModels, int unresolvedNonTargetModels) {}

    private static boolean collectGraph(BlockStateModel root, BlockState state, boolean target,
            ThinSssSpriteEligibility uses, List<BlockStateModelPart> parts,
            Set<Identifier> targetBlockSprites) {
        return ThinSssModelGraphWalker.walk(root, model -> {
            if (model instanceof SingleVariant single) {
                return ThinSssModelGraphWalker.Node.part(((SingleVariantAccessor) single).metallum$getPart());
            }
            if (model instanceof WeightedVariants weighted) {
                List<BlockStateModel> variants = ((WeightedVariantsAccessor) weighted).metallum$getVariants()
                        .unwrap().stream().map(entry -> entry.value()).toList();
                return ThinSssModelGraphWalker.Node.children(ThinSssModelGraphWalker.Kind.WEIGHTED, variants);
            }
            if (model instanceof MultiPartModel multipart) {
                // collectParts initializes the state's selector result; inspect every selected child
                // and every weight beneath it, not the one random part chosen for a mesh build.
                parts.clear();
                multipart.collectParts(RandomSource.create(Block.getId(state)), parts);
                List<BlockStateModel> children = ((MultiPartModelAccessor) multipart).metallum$getSelectedModels();
                if (children == null) return ThinSssModelGraphWalker.Node.unknown();
                return ThinSssModelGraphWalker.Node.children(ThinSssModelGraphWalker.Kind.MULTIPART, children);
            }
            return ThinSssModelGraphWalker.Node.unknown();
        }, part -> collectPart(part, target, uses, targetBlockSprites), ignored -> {});
    }

    private static void collectPart(BlockStateModelPart part, boolean target, ThinSssSpriteEligibility uses,
            Set<Identifier> targetBlockSprites) {
        if (part == null) throw new IllegalStateException("Baked variant contains a null model part");
        recordSprite(part.particleMaterial().sprite().contents().name(), target, uses, targetBlockSprites);
        for (Direction direction : Direction.values()) {
            for (var quad : part.getQuads(direction)) {
                recordSprite(quad.materialInfo().sprite().contents().name(), target, uses, targetBlockSprites);
            }
        }
        for (var quad : part.getQuads(null)) {
            recordSprite(quad.materialInfo().sprite().contents().name(), target, uses, targetBlockSprites);
        }
    }

    private static void recordSprite(Identifier sprite, boolean target, ThinSssSpriteEligibility uses,
            Set<Identifier> targetBlockSprites) {
        uses.recordSprite(sprite, target);
        if (target) targetBlockSprites.add(sprite);
    }
}
