package com.metallum.client.gui.style;

import com.metallum.client.renderer.style.VisualStyleDefinition;

import java.io.IOException;
import java.util.List;

/** Storage abstraction decoupling the Style Editor UI from the backing JSON/pack repository. */
public interface PresetRepository {
    List<PresetEntry> listAll() throws IOException;

    void reload();

    PresetEntry saveNew(VisualStyleDefinition definition, VisualStyleDefinition parent) throws IOException;

    PresetEntry overwrite(PresetEntry target, VisualStyleDefinition updated, VisualStyleDefinition parent) throws IOException;

    PresetEntry rename(PresetEntry target, String newName, VisualStyleDefinition parent) throws IOException;

    void delete(PresetEntry target) throws IOException;

    String exportJson(VisualStyleDefinition definition, VisualStyleDefinition parent);

    VisualStyleDefinition importJson(String json);
}
