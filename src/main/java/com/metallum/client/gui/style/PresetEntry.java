package com.metallum.client.gui.style;

import com.metallum.client.renderer.style.VisualStyleDefinition;

import java.util.Objects;

/** Abstract entry representing a built-in, resource-pack, or user-saved style preset. */
public record PresetEntry(
        String id,
        boolean builtIn,
        VisualStyleDefinition definition,
        VisualStyleDefinition parentDefinition
) {
    public PresetEntry {
        id = Objects.requireNonNull(id, "id");
        Objects.requireNonNull(definition, "definition");
        parentDefinition = parentDefinition != null ? parentDefinition : definition;
    }

    public String name() {
        return definition.localizedName();
    }

    public String parentName() {
        return parentDefinition.localizedName();
    }

    public StyleDraft toDraft() {
        return StyleDraft.fromDefinition(definition, parentDefinition);
    }
}
