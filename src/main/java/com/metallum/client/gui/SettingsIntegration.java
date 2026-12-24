package com.metallum.client.gui;

import net.fabricmc.loader.api.FabricLoader;

/** Synchronizes the standalone editor with an installed external options screen. */
public interface SettingsIntegration {
    default boolean hasPendingChanges() {
        return false;
    }

    default void synchronize() {}

    default void synchronizeIfClean() {
        if (!hasPendingChanges()) synchronize();
    }

    static SettingsIntegration installed() {
        return Holder.INTEGRATION;
    }

    final class Holder {
        private static final SettingsIntegration NONE = new SettingsIntegration() {};
        private static final SettingsIntegration INTEGRATION = load();

        private Holder() {}

        private static SettingsIntegration load() {
            FabricLoader loader = FabricLoader.getInstance();
            if (!loader.isModLoaded("sodium")) return NONE;
            return loader.getEntrypoints("metallum:settings_integration", SettingsIntegration.class)
                    .stream().findFirst().orElse(NONE);
        }
    }
}
