package com.metallum.client.compat.modmenu;

import com.metallum.client.gui.MetallumSettingsScreen;
import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

public final class MetallumModMenu implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return MetallumSettingsScreen::new;
    }
}
