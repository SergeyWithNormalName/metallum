package com.metallum.client.material.labpbr;

import net.minecraft.resources.Identifier;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Collects proven sprite uses and conservatively handles model graphs with hidden non-target use. */
final class ThinSssSpriteEligibility {
    private final Map<Identifier, Use> uses = new HashMap<>();
    private int unresolvedTargetModels;
    private int unresolvedNonTargetModels;

    void recordSprite(Identifier sprite, boolean targetBlock) {
        Use use = uses.computeIfAbsent(sprite, ignored -> new Use());
        if (targetBlock) use.target = true;
        else use.nonTarget = true;
    }

    void recordUnresolvedModel(boolean targetBlock) {
        if (targetBlock) unresolvedTargetModels++;
        else unresolvedNonTargetModels++;
    }

    int unresolvedTargetModels() { return unresolvedTargetModels; }
    int unresolvedNonTargetModels() { return unresolvedNonTargetModels; }

    String exclusionReason(Identifier sprite) {
        if (unresolvedNonTargetModels != 0) return "unresolved_non_target_model_graph";
        Use use = uses.get(sprite);
        if (use == null) return "not_enumerated";
        if (use.nonTarget) return "shared_with_non_target_block_model";
        if (!use.target) return "no_target_block_model_use";
        return "eligible";
    }

    Set<Identifier> eligibleSprites() {
        // An unknown non-target graph has no complete sprite enumeration. Any target sprite could
        // be shared, so no tag fallback can be proven safe for this generation.
        if (unresolvedNonTargetModels != 0) return Set.of();
        Set<Identifier> eligible = new HashSet<>();
        for (Map.Entry<Identifier, Use> entry : uses.entrySet()) {
            if (LabPbrFormat.isTargetOnlySpriteUse(entry.getValue().target, entry.getValue().nonTarget)) {
                eligible.add(entry.getKey());
            }
        }
        return Set.copyOf(eligible);
    }

    private static final class Use {
        boolean target;
        boolean nonTarget;
    }
}
