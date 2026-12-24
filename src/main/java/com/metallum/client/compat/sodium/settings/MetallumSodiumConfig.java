package com.metallum.client.compat.sodium.settings;

import com.metallum.Metallum;
import net.caffeinemc.mods.sodium.client.config.ConfigManager;
import net.caffeinemc.mods.sodium.api.config.structure.StatefulOptionBuilder;
import net.caffeinemc.mods.sodium.api.config.structure.OptionBuilder;
import com.metallum.client.gui.SettingsIntegration;
import com.metallum.client.gui.SettingsDraft;
import com.metallum.client.gui.MetallumSettingsOptions;

import net.caffeinemc.mods.sodium.api.config.ConfigEntryPoint;
import net.caffeinemc.mods.sodium.api.config.ConfigState;
import net.caffeinemc.mods.sodium.api.config.StorageEventHandler;
import net.caffeinemc.mods.sodium.api.config.option.OptionFlag;
import net.caffeinemc.mods.sodium.api.config.structure.ConfigBuilder;
import net.caffeinemc.mods.sodium.client.config.structure.Config;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

public final class MetallumSodiumConfig implements ConfigEntryPoint, SettingsIntegration {
    private static final StorageEventHandler STORAGE_HANDLER = () -> {
        // Each option binding persists the updated immutable config immediately.
    };

    @Override
    public void registerConfigLate(final ConfigBuilder builder) {
        builder.registerOwnModOptions().setName(Metallum.DISPLAY_NAME)
                .addPage(builder.createOptionPage()
                        .setName(Component.translatable("metallum.options.page"))
                        .addOptionGroup(builder.createOptionGroup()
                                .setName(Component.translatable("metallum.options.group.summary"))
                                .addOption(builder.createEnumOption(
                                                Identifier.fromNamespaceAndPath("metallum", "graphics_preset"),
                                                QuickGraphicsPreset.class)
                                        .setStorageHandler(STORAGE_HANDLER)
                                        .setName(Component.translatable("metallum.options.graphics_preset.name"))
                                        .setTooltip(Component.translatable("metallum.quick.graphics.tooltip"))
                                        .setFlags(OptionFlag.REQUIRES_GAME_RESTART)
                                        .setElementNameProvider(preset -> Component.translatable(preset.translationKey()))
                                        .setAllowedValuesProvider(ignored -> QuickGraphicsPreset.allowedValues(),
                                                ConfigState.UPDATE_ON_APPLY, ConfigState.UPDATE_ON_REBUILD)
                                        .setDefaultValue(QuickGraphicsPreset.MEDIUM)
                                        .setBinding(QuickGraphicsPreset::apply, QuickGraphicsPreset::detect)
                                        .setApplyHook(MetallumSodiumConfig::resynchronizeCoupledSodiumBindings))
                                .addOption(builder.createEnumOption(
                                                Identifier.fromNamespaceAndPath("metallum", "visual_style"),
                                                QuickVisualStyle.class)
                                        .setStorageHandler(STORAGE_HANDLER)
                                        .setName(Component.translatable("metallum.options.visual_style.name"))
                                        .setTooltip(Component.translatable("metallum.quick.style.tooltip"))
                                        .setElementNameProvider(QuickVisualStyle::displayName)
                                        .setAllowedValuesProvider(ignored -> QuickVisualStyle.allowedValues(),
                                                ConfigState.UPDATE_ON_APPLY, ConfigState.UPDATE_ON_REBUILD)
                                        .setDefaultValue(QuickVisualStyle.VANILLA)
                                        .setBinding(QuickVisualStyle::apply, QuickVisualStyle::detect)
                                        .setApplyHook(MetallumSodiumConfig::resynchronizeCoupledSodiumBindings))
                                ));
    }

    static void registerAdvancedConfig(final ConfigBuilder builder) {
        var options = builder.registerOwnModOptions().setName(Metallum.DISPLAY_NAME);
        for (var page : MetallumSettingsOptions.create().pages()) {
            var sodiumPage = builder.createOptionPage().setName(page.name());
            for (var group : page.groups()) {
                var sodiumGroup = builder.createOptionGroup().setName(group.name());
                for (SettingsDraft.Option option : group.options()) {
                    sodiumGroup.addOption(toSodium(builder, option));
                }
                sodiumPage.addOptionGroup(sodiumGroup);
            }
            options.addPage(sodiumPage);
        }
    }

    private static OptionBuilder toSodium(final ConfigBuilder builder, final SettingsDraft.Option option) {
        return switch (option) {
            case SettingsDraft.BooleanOption value -> bind(builder.createBooleanOption(value.id()), value);
            case SettingsDraft.IntegerOption value -> {
                var range = value.range();
                yield bind(builder.createIntegerOption(value.id())
                        .setRange(range.min(), range.max(), range.step())
                        .setValueFormatter(value::formatValue), value);
            }
            case SettingsDraft.EnumOption<?> value -> enumOption(builder, value);
            case SettingsDraft.ExternalButtonOption value -> builder.createExternalButtonOption(value.id())
                    .setName(value.getName()).setTooltip(value.getTooltip())
                    .setScreenConsumer(value.getCurrentScreenConsumer());
            default -> throw new IllegalArgumentException("Unknown MacLuma option " + option.id());
        };
    }

    private static <E extends Enum<E>> OptionBuilder enumOption(
            final ConfigBuilder builder, final SettingsDraft.EnumOption<E> value) {
        return bind(builder.createEnumOption(value.id(), value.getEnumClass())
                .setElementNameProvider(value::getElementName)
                .setAllowedValuesProvider(state -> value.allowedValues(values(state)),
                        ConfigState.UPDATE_ON_APPLY, ConfigState.UPDATE_ON_REBUILD), value);
    }

    private static <T> OptionBuilder bind(final StatefulOptionBuilder<T> option, final SettingsDraft.ValueOption<T, ?> value) {
        option.setStorageHandler(STORAGE_HANDLER);
        option.setName(value.getName()).setTooltip(value::describe)
                .setDefaultValue(value.defaultValue()).setBinding(value.setter(), value.getter());
        if (value.enabledDependencies().length > 0) {
            option.setEnabledProvider(state -> value.enabledProvider().test(values(state)), value.enabledDependencies());
        } else if (!value.isEnabled()) {
            option.setEnabled(false);
        }
        if (value.restartRequired()) option.setFlags(OptionFlag.REQUIRES_GAME_RESTART);
        if (value.resynchronizeBindings()) option.setApplyHook(MetallumSodiumConfig::resynchronizeCoupledSodiumBindings);
        return option;
    }

    private static SettingsDraft.Values values(final ConfigState state) {
        return new SettingsDraft.Values() {
            @Override public boolean readBooleanOption(final Identifier id) {
                return state instanceof Config config ? config.readBooleanOption(id, false) : state.readBooleanOption(id);
            }

            @Override public <E extends Enum<E>> E readEnumOption(final Identifier id, final Class<E> type) {
                return state instanceof Config config ? config.readEnumOption(id, type, false) : state.readEnumOption(id, type);
            }
        };
    }

    @Override
    public boolean hasPendingChanges() {
        return ConfigManager.CONFIG != null && ConfigManager.CONFIG.anyOptionChanged();
    }

    @Override
    public void synchronize() {
        if (ConfigManager.CONFIG != null) resynchronizeCoupledSodiumBindings(ConfigManager.CONFIG);
    }

    static void resynchronizeCoupledSodiumBindings(final ConfigState state) {
        if (state instanceof Config config) {
            // Sodium saves a default if the bound value is invalid. Refresh dynamic
            // choice lists before validating values that another settings page just saved.
            config.invalidateGlobalRebuildDependents();
            config.resetAllOptionsFromBindings();
        }
    }

}
