package com.metallum.client.material.labpbr;

import net.minecraft.resources.Identifier;

import java.util.Set;

/** CPU-only default target policy; synchronized tags provide modded leaves and pack extensions. */
public final class ThinSssMaterialPolicy {
    private static final Set<Identifier> VANILLA_PLANTS = Set.of(
            Identifier.fromNamespaceAndPath("minecraft", "short_grass"),
            Identifier.fromNamespaceAndPath("minecraft", "tall_grass"),
            Identifier.fromNamespaceAndPath("minecraft", "fern"),
            Identifier.fromNamespaceAndPath("minecraft", "large_fern"),
            Identifier.fromNamespaceAndPath("minecraft", "vine"),
            Identifier.fromNamespaceAndPath("minecraft", "sugar_cane"),
            Identifier.fromNamespaceAndPath("minecraft", "pale_hanging_moss"),
            Identifier.fromNamespaceAndPath("minecraft", "hanging_roots")
    );

    private ThinSssMaterialPolicy() {}

    public static boolean isVanillaPlant(Identifier blockId) {
        return VANILLA_PLANTS.contains(blockId);
    }

    public static boolean isDefaultTarget(
            Identifier blockId,
            boolean inSynchronizedMinecraftLeavesTag,
            boolean inOptionalMetallumExtensionTag) {
        return inSynchronizedMinecraftLeavesTag
                || isVanillaPlant(blockId)
                || inOptionalMetallumExtensionTag;
    }
}
