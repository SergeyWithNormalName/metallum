package com.metallum.client.compat.sodium.settings;

import com.metallum.Metallum;
import com.metallum.client.gui.MetallumSettingsOptions;
import com.metallum.client.renderer.style.AppearanceSettings;
import com.metallum.client.renderer.style.VisualStyle;
import com.metallum.client.renderer.style.VisualStyleDefinition;
import com.metallum.client.renderer.style.VisualStyleRegistry;
import com.metallum.client.renderer.style.VisualStyleRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * Quick Sodium style selector synchronized with {@link VisualStyleRegistry}.
 * Exposes the four current base styles plus a truthful Custom display
 * when a custom JSON preset or resource-pack style is active.
 */
public enum QuickVisualStyle {
    VANILLA(VisualStyle.VANILLA),
    @Deprecated NATURAL(VisualStyle.REALISM),
    REALISTIC(VisualStyle.REALISM),
    OVERCAST(VisualStyle.TWILIGHT),
    BRIGHT_MAGIC(VisualStyle.PAINTERLY),
    CUSTOM(null),
    /** Old Sodium enum ID retained for persisted quick-option compatibility. */
    @Deprecated DARK(VisualStyle.TWILIGHT);

    private final VisualStyle style;

    QuickVisualStyle(final VisualStyle style) {
        this.style = style;
    }

    public String translationKey() {
        return this == DARK ? OVERCAST.translationKey()
                : this == NATURAL ? REALISTIC.translationKey()
                : "metallum.quick.style." + name().toLowerCase(Locale.ROOT);
    }

    public Component displayName() {
        if (this == CUSTOM) {
            Optional<VisualStyleDefinition> activeDef = VisualStyleRegistry.global()
                    .find(VisualStyleRuntime.activeStyleId());
            if (activeDef.isPresent() && !activeDef.get().isBuiltInLayer()) {
                return Component.literal(activeDef.get().localizedName());
            }
            try {
                var activePreset = AppearanceSettings.store().loadActive();
                if (activePreset.isPresent() && !activePreset.get().name().isBlank()) {
                    return Component.literal(activePreset.get().name());
                }
            } catch (java.io.IOException ignored) {
            }
        }
        return Component.translatable(translationKey());
    }

    public static Set<QuickVisualStyle> allowedValues() {
        return EnumSet.of(VANILLA, REALISTIC, OVERCAST, BRIGHT_MAGIC, CUSTOM);
    }

    static QuickVisualStyle fromStyle(final VisualStyle style, final boolean savedAppearance) {
        if (savedAppearance || style == null) {
            return CUSTOM;
        }
        for (QuickVisualStyle value : values()) {
            if (value != DARK && value != NATURAL && value.style == style.selection()) {
                return value;
            }
        }
        return CUSTOM;
    }

    public static QuickVisualStyle detect() {
        try {
            String activeId = VisualStyleRuntime.activeStyleId();
            boolean nonBuiltInId = VisualStyle.tryParse(activeId).isEmpty();
            boolean hasActiveOverride = nonBuiltInId
                    || AppearanceSettings.loadActiveFullDefinition().isPresent()
                    || AppearanceSettings.store().loadActive().isPresent();
            return fromStyle(VisualStyleRuntime.activeStyle(), hasActiveOverride);
        } catch (java.io.IOException failure) {
            Metallum.LOGGER.warn("Unable to read applied appearance; retaining advanced style", failure);
            return CUSTOM;
        }
    }

    public static void apply(final QuickVisualStyle value) {
        if (value == CUSTOM) {
            return; // A display value never overwrites the advanced appearance.
        }
        try {
            AppearanceSettings.selectBuiltIn(MetallumSettingsOptions.applyVisualStyleSelection(
                    com.metallum.client.renderer.RendererConfig.load(), value.style));
        } catch (java.io.IOException failure) {
            Metallum.LOGGER.warn("Unable to clear applied appearance; preserving style", failure);
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getResourceManager() != null) {
            VisualStyleRegistry.global().reloadWithResourceManager(mc.getResourceManager());
        }
        VisualStyleRuntime.setAppearance(
                value.style,
                com.metallum.client.renderer.style.StyleCustomization.defaults(value.style)
        );
    }
}
